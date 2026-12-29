# WearBox

Wearhyst's Wireless ADB transport adapter. Apache-2.0; adapted from the original kerneldroid/WearBox project (see [central notices](../../Licenses/README.md)).

The phone uses the owner's explicit pairing credentials, a protected stable key and TLS transport for authenticated watch connectivity. Reconnection is scoped to the previously paired device; installations and removals remain application-authorized operations, not unrestricted shell workflows.

## Verify

From Wearhyst root:

```sh
./gradlew :wireless:testDebugUnitTest
```

See [wireless pairing](../../INSTALL.md), [inventory ownership](../../docs/PUSH-INVENTORY.md), and [safe install resume](../../docs/RESUME.md). Actual device pairing, reconnect behavior and package visibility still require a physical watch test.
