package com.shieldra.app.presentation.settings

/**
 * Where this app is distributed. One constant because two surfaces must agree byte for byte: the
 * link the owner copies from Settings and the QR image he shows to someone else.
 *
 * The URL names this package only. It does not claim the app is public: a Play listing can be
 * restricted to internal testers, and the string beside the QR says nothing about availability.
 */
object StoreLink {
    const val URL: String = "https://play.google.com/store/apps/details?id=com.shieldra.app"
}
