# Safe install resume

A normal selected batch retains its pending build and progress in the current
app process across watch-link loss. A completed and acknowledged item is removed
immediately, including when the following inventory refresh fails. The current
item retains at most one private cached APK (64 MiB cap), validated against the
captured signer, package and SHA-256; no completed APKs are held. The frozen
profile, catalogue revision, selection, options and motion setting must match
the original request. Explicit disconnect, selection changes, signer/profile/
catalogue changes, and closing the app process discard the queue, rather than
replay an outdated request.

After authenticated same-device reconnect, unstarted transfers can resume
automatically while the app is foreground. For ADB an uncertain acknowledgement
is checked against the installed base APK SHA-256. Identical bytes are already
done; only an unchanged baseline (including absent) may be retried automatically.
Push has no exact customized APK hash in its inventory: an uncertain
acknowledgement therefore requires pressing Resume installation, which reuses
the prepared local APK. Different-device requests and fresh-style reset,
signature-conflict reinstall, and cross-package replacement are never replayed.
No partial channel transfer is assumed resumable: those transports do not
provide a portable durable byte-offset acknowledgement.

The selection bar displays a paused progress count and Resume action;
Clear selection cancels the pending batch. Process death is not a durable
resume, and any old temporary APKs are cleaned on next launch.
