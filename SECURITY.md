# Security

## Reporting a vulnerability

Please don't open a public issue for a security problem.

Report it privately through GitHub: on this repository, open **Security**, then **Report a vulnerability**. Say what the problem is, which version of Calling it's in, which provider it concerns if any, and how to reproduce it. Leave real tokens, App Certificates and user details out of the report.

We'll confirm we have the report, and tell you what we find and when a fix is released.

A problem in a provider's own SDK (Agora's) is for that vendor to fix. Tell us too, so that Calling can move to the fixed version.

## Supported versions

Fixes go into the newest release. Calling's API only grows within a major version, so an app on an older release of the same major version can move to it. [CONTRIBUTING.md](CONTRIBUTING.md#the-public-api) has the few cases that ask an app for a code change, such as a `when` with no `else` over a list that gained an entry.
