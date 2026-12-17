package com.dallay.onyx

import android.content.Intent
import android.net.Uri

/** Converts the platform-neutral request to an Android view intent with only approved permissions. */
fun attachmentOpenIntent(request: AttachmentOpenRequest): Intent {
    val intent = Intent(request.action).setDataAndType(Uri.parse(request.uri), request.mimeType)
    if (request.grantsReadPermission) intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (request.grantsWritePermission) intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    return intent
}