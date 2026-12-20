package com.alroy.pointify.community.firebase

import org.json.JSONObject

/** Exact packaged Preview opt-ins; not remotely supplied permissions. */
class PreviewRegularReceiptConfig private constructor(
    val publicationReceiptsEnabled: Boolean,
    val hideReceiptsEnabled: Boolean,
) {
    companion object {
        fun fromPackagedOptions(environment: FirebaseEnvironment, options: JSONObject): PreviewRegularReceiptConfig {
            val preview = environment == FirebaseEnvironment.PREVIEW
            val publish = preview && options.opt("enableRegularPublicationReceipts") == true
            val hide = shouldUseRegularHideReceipt(
                isPreview = preview,
                publicationReceiptsEnabled = publish,
                hideReceiptsEnabled = options.opt("enableRegularHideReceipts") == true,
            )
            return PreviewRegularReceiptConfig(publish, hide)
        }
    }
}
