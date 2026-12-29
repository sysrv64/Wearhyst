// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 WearBox contributors

// Wearhyst adaptation of WearBox, Copyright (c) 2026 WearBox contributors (Apache-2.0).
package dev.kerneldroid.wearbox.pairing

/**
 * Outcome of an ADB pairing attempt.
 *
 * @param success true when the pairing code was accepted and peer info exchanged.
 * @param message human-readable failure reason (null on success).
 * @param peerDeviceGuid the server's device GUID when the server sent
 *   PeerInfoType.ADB_DEVICE_GUID (Wear OS adbd does).
 */
data class PairingResult(
    val success: Boolean,
    val message: String? = null,
    val peerDeviceGuid: String? = null,
) {
    companion object {
        fun success(peerDeviceGuid: String? = null): PairingResult =
            PairingResult(true, peerDeviceGuid = peerDeviceGuid)

        fun failure(reason: String): PairingResult =
            PairingResult(false, message = reason)
    }
}