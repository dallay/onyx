package com.dallay.onyx

/** Platform-neutral contract for handing one validated attachment URI to its native viewer. */
data class AttachmentOpenRequest(
    val action: String,
    val uri: String,
    val mimeType: String,
    val grantsReadPermission: Boolean,
    val grantsWritePermission: Boolean,
)

/** Creates the read-only request shared by Android's host and the Android test target. */
fun attachmentOpenRequest(uri: String, mimeType: String): AttachmentOpenRequest =
    AttachmentOpenRequest(
        action = "android.intent.action.VIEW",
        uri = uri,
        mimeType = mimeType,
        grantsReadPermission = true,
        grantsWritePermission = false,
    )