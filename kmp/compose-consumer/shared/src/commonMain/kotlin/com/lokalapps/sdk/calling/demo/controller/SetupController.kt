package com.lokalapps.sdk.calling.demo.controller

import com.lokalapps.sdk.calling.demo.backend.*
import com.lokalapps.sdk.calling.demo.data.*
import com.lokalapps.sdk.calling.demo.presentation.*
import com.lokalapps.sdk.calling.demo.providers.*
import com.lokalapps.sdk.calling.demo.sdk.*

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

/**
 * The Users and Credentials screens: the test users and their partners, the user being set up, the backend jobs
 * for them (their status with the provider, then credentials) and the credentials form.
 */
class SetupController internal constructor(private val session: DemoSession) {
    private val provider get() = session.provider
    private val backend get() = session.backend
    private val capabilities get() = session.capabilities
    private val form get() = session.form
    private val backendSteps get() = session.backendSteps

    /** The form: the user being set up, their partner and the provider's settings. */
    val input: StateFlow<SetupInput> = session.form.state
    /** The current user's backend jobs, for the credentials screen. */
    internal val steps: StateFlow<List<BackendStep>> = session.backendSteps.steps
    /** Each user's status with the provider, for providers that create users. */
    internal val userStatuses: StateFlow<Map<String, UserStatus>> = session.backendSteps.userStatuses
    /** The running credentials job for the form; a newer one replaces it. */
    private var credentialsJob: Job? = null

    /** The test users: four built in, plus any added here. */
    val users: StateFlow<List<DemoUser>> = DemoUsers.users
    /** Called with the users and partners to save after each change; the platform hands them back to [restoreUsers]. */
    var onUsersChanged: ((String) -> Unit)? = null
    init {
        DemoUsers.onChange = { onUsersChanged?.invoke(it) }
        // A provider that creates users: show each user's status with it, on start and when users or the provider change.
        session.scope.launch { combine(users, DemoProviders.selection) { _, _ -> }.collect { checkUsers() } }
    }
    /** After a restart, before [restoreUser]: the users added here and each user's partner. */
    fun restoreUsers(saved: String?) = DemoUsers.restore(saved)
    /**
     * Adds a user, or returns why it can't: a picked provider may refuse the ID. A provider that creates users gets
     * the new one created at once.
     */
    fun addUser(id: String, name: String): String? = DemoUsers.add(id, name) { userId ->
        DemoProviders.picked.value.firstNotNullOfOrNull { it.newUserProblem(userId) }
    }.also { problem ->
        if (problem == null && capabilities.createsUsers) createUser(id.trim())
    }
    fun removeUser(id: String) { if (id != input.value.userId) DemoUsers.remove(id) }
    internal fun isAddedUser(id: String) = DemoUsers.isAdded(id)
    /** Who this phone calls. Kept per user, and for the SDK's own connects. */
    fun choosePartner(id: String) {
        val userId = input.value.userId ?: return
        DemoUsers.choosePartner(userId, id)
        form.choosePartner(id)
        session.callConfig = session.callConfig?.let { if (it.userId == userId) it.copy(peerId = id) else it }
        session.documents.reset(TestDocument.CALL)
    }

    /** After a restart: picks the last connected user again, so the SDK can connect as them by itself. */
    fun restoreUser(userId: String?) {
        if (userId == null || input.value.userId != null) return
        selectUser(userId)
        // No credentials yet: the SDK's own connect asks the backend for them.
        session.callConfig = input.value.setup()?.takeIf { it.problem() == null }
    }
    fun selectUser(id: String) {
        // Edits belong to one user: switching starts again from the new user's defaults.
        if (form.select(id)) session.documents.resetAll()
        prepareUser()
    }
    /** Back to the Users screen: no user is being set up. */
    fun deselectUser() = form.deselect()
    /** Another provider was picked: its users and credentials start again. */
    internal fun clear() {
        credentialsJob?.cancel()
        backendSteps.clear()
        form.deselect()
    }

    /**
     * Runs the backend jobs for the user on the credentials screen, in order: their status with the provider, then
     * credentials. A user the provider needs created waits for the tester to create them.
     */
    private fun prepareUser() {
        val userId = input.value.userId ?: return
        val creates = capabilities.createsUsers
        backendSteps.show(listOfNotNull(
            BackendStep(BackendStep.Kind.USER, "User on ${provider.name}", if (creates) BackendStep.State.RUNNING else BackendStep.State.DONE,
                if (creates) "Checking…" else "No setup needed"),
            BackendStep(BackendStep.Kind.CREDENTIALS, "Token", BackendStep.State.WAITING, "Waiting for the user"),
            BackendStep(BackendStep.Kind.CALL, "Room", BackendStep.State.WAITING, "Made when you call").takeIf { capabilities.preparesCalls },
        ))
        credentialsJob?.cancel()
        credentialsJob = session.scope.launch {
            if (creates && !checkUser(userId)) {
                backendSteps.set(BackendStep.Kind.CREDENTIALS, BackendStep.State.WAITING, "Create the user first")
                return@launch
            }
            issueForForm()
        }
    }

    /** Asks the backend whether [userId] exists, and shows the answer on the user's row and the user step. */
    private suspend fun checkUser(userId: String): Boolean {
        // An answer that comes after another provider was picked is about the old provider: it isn't shown.
        val asked = provider
        backendSteps.userStatus(userId, UserStatus(UserStatus.State.CHECKING))
        val ready = backendSteps.run("user ready", JsonPrimitive(userId),
            onFailure = { if (provider === asked) showUser(userId, UserStatus(UserStatus.State.FAILED, it)) },
            job = { backend.userReady(userId) }, output = { JsonPrimitive(it) }) ?: return false
        if (provider !== asked) return false
        showUser(userId, UserStatus(if (ready) UserStatus.State.READY else UserStatus.State.MISSING))
        return ready
    }

    private fun showUser(userId: String, status: UserStatus) {
        backendSteps.userStatus(userId, status)
        if (input.value.userId != userId) return
        val (state, detail) = when (status.state) {
            UserStatus.State.CHECKING -> BackendStep.State.RUNNING to "Checking…"
            UserStatus.State.CREATING -> BackendStep.State.RUNNING to "Creating…"
            UserStatus.State.READY -> BackendStep.State.DONE to "Created"
            UserStatus.State.MISSING -> BackendStep.State.ACTION_NEEDED to "Not created yet"
            UserStatus.State.FAILED -> BackendStep.State.FAILED to status.detail
        }
        backendSteps.set(BackendStep.Kind.USER, state, detail)
    }

    /** Creates [id] with the provider; then, if they're being set up, makes their credentials. */
    fun createUser(id: String) {
        if (session.disposed) return
        val user = users.value.firstOrNull { it.id == id } ?: return
        val asked = provider
        session.scope.launch {
            showUser(id, UserStatus(UserStatus.State.CREATING))
            backendSteps.run("create user", JsonPrimitive(id),
                onFailure = { if (provider === asked) showUser(id, UserStatus(UserStatus.State.FAILED, it)) },
                job = { backend.createUser(user) }, output = { JsonPrimitive("created") }) ?: return@launch
            if (provider !== asked) return@launch
            showUser(id, UserStatus(UserStatus.State.READY))
            if (input.value.userId == id) prepareUser()
        }
    }

    /** Runs the current user's backend jobs again, after a failure. */
    fun retryBackend() = prepareUser()

    /** For providers that create users: asks the backend about every user it hasn't answered for yet. */
    private fun checkUsers() {
        if (!capabilities.createsUsers) return
        users.value.filter { it.id !in backendSteps.userStatuses.value }.forEach { user -> session.scope.launch { checkUser(user.id) } }
    }

    /**
     * Asks the backend for the form's credentials and fills them in, unless they're typed by hand. Returns false if
     * it failed, or if the form moved on meanwhile (another user or other settings), which then asks again itself.
     */
    private suspend fun issueForForm(): Boolean {
        val setup = input.value.setup() ?: return false
        if (setup.manualCredentials) {
            backendSteps.set(BackendStep.Kind.CREDENTIALS, BackendStep.State.DONE, "Entered by hand"); return true
        }
        backendSteps.set(BackendStep.Kind.CREDENTIALS, BackendStep.State.RUNNING, "Issuing…")
        val fresh = session.issue(setup) { backendSteps.set(BackendStep.Kind.CREDENTIALS, BackendStep.State.FAILED, it) } ?: return false
        val now = input.value.setup()
        if (now == null || now.userId != fresh.userId || now.manualCredentials || !provider.sameSettings(now, fresh)) return false
        form.fill(fresh.copy(peerId = now.peerId))
        backendSteps.set(BackendStep.Kind.CREDENTIALS, BackendStep.State.DONE,
            if (capabilities.tokenLifetime) "Issued, lasts ${lifetimeText(backend.lifetimeSeconds)}" else "Issued")
        return true
    }

    /** The form's settings changed: new credentials, once the user is ready. */
    internal fun reissue() {
        val userId = input.value.userId ?: return
        if (capabilities.createsUsers && backendSteps.userStatuses.value[userId]?.state != UserStatus.State.READY) return
        credentialsJob?.cancel()
        credentialsJob = session.scope.launch { issueForForm() }
    }

    /** Why [setup] can't connect, or null if it can: every provider's checks, the user's status, then this provider's own. */
    internal fun problemWith(setup: DemoSetup): String? = setup.problem() ?: userProblem(setup.userId) ?: provider.problem(setup)

    private fun userProblem(userId: String): String? =
        if (capabilities.createsUsers && backendSteps.userStatuses.value[userId]?.state != UserStatus.State.READY)
            "Create ${userName(userId)} on ${provider.name} first." else null
    /** The provider's setup fields, which the credentials screen shows. */
    internal val fields: List<SetupField> get() = provider.fields
    internal val note: String get() = provider.setupNote
    internal fun manualNote(userId: String) = provider.manualNote(userId)
    /** A short description of the setup for the lobby's header, such as the channel. */
    internal fun summary(input: SetupInput): String = input.setup()?.let(provider::summary).orEmpty()
    internal fun setManualTokens(enabled: Boolean) {
        form.setManualCredentials(enabled)
        session.documents.reset(TestDocument.TOKENS)
        if (enabled) backendSteps.set(BackendStep.Kind.CREDENTIALS, BackendStep.State.DONE, "Entered by hand") else reissue()
    }
    /** Changes one of the provider's setup fields, by key. A changed setting asks the backend for new credentials. */
    internal fun editField(key: String, value: String) { if (form.edit(key, value)) reissue() }
    /** New credentials from the backend, back in automatic mode. */
    internal fun refreshToken() {
        if (session.disposed || input.value.userId == null) return
        form.setManualCredentials(false)
        session.documents.reset(TestDocument.TOKENS)
        credentialsJob?.cancel()
        credentialsJob = session.scope.launch {
            session.message.value = if (issueForForm()) DemoStatus("Token refreshed. Connect to use it.")
                else DemoStatus(provider.configurationError ?: "Couldn't get new credentials; the Backend steps above say why.", isError = true)
        }
    }
}
