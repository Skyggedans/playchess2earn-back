package com.playchess2earn.chess.notification.push


/**
 * The platform a registered [DeviceToken] belongs to, and the gorush platform
 * code used when pushing to it.
 *
 * The Flutter client uses `firebase_messaging` on every platform, so all tokens
 * are FCM registration tokens — gorush platform `2` (FCM), which relays to APNs
 * for iOS. If raw APNs device tokens are ever registered instead, map [IOS] to
 * gorush code `1` (direct APNs) and enable `ios` in the gorush config.
 */
enum class DevicePlatform(val gorushCode: Int) {
    ANDROID(2),
    IOS(2),
    WEB(2),
}
