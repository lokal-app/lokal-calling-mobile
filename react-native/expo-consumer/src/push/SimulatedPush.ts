import { LokalCalling } from '@lokal-dev/react-native-calling';
import { AppRegistry } from 'react-native';

import { demoReady, log, time } from '../sdk/CallingSetup';

// Test only: the JS push path. With `--js-push`, the device relay's Android pushes reach JS through a headless task
// (modules/simulated-push, SimulatedPushJsService), as `@react-native-firebase/messaging`'s background handler does.
// Registered at the top level, like the providers: the task can start JS with no screen.

/** Startup bound for the JS task; SimulatedRingService keeps the process active until ringing ends. */
const BUSY_MILLIS = 9_000;

AppRegistry.registerHeadlessTask('SimulatedPush', () => async (data: Record<string, string>) => {
  await demoReady;
  const handled = LokalCalling.handlePush(data);
  log(`JS push at ${time()}: handlePush(${JSON.stringify(data)}) = ${handled}`);
  const push = handled ? readPush(data.lokal_calling) : null;
  if (push?.action === 'ring' && push.call_id) await callRings(push.call_id);
});

function readPush(text: string | undefined): { action?: string; call_id?: string } | null {
  try {
    return text ? JSON.parse(text) : null;
  } catch {
    return null;
  }
}

/** Resolves when the pushed call is current, or after BUSY_MILLIS. The native relay service owns the ring lifetime. */
function callRings(callId: string): Promise<void> {
  return new Promise((resolve) => {
    let done = false;
    const finish = (): void => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      subscription.remove();
      log(`JS push at ${time()}: ${LokalCalling.currentCall()?.callId === callId ? 'the call rings' : 'gave up waiting for the call'}`);
      resolve();
    };
    const timer = setTimeout(finish, BUSY_MILLIS);
    const subscription = LokalCalling.addCurrentCallListener((call) => {
      if (call?.callId === callId) finish();
    });
    if (LokalCalling.currentCall()?.callId === callId) finish();
  });
}
