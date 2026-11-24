package com.playchess2earn.chess.notification

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The set of notification types this server can send, written down.
 *
 * Adding a value to [NotificationType] is not a backend-only change. The
 * Flutter client mirrors this enum, and a wire value it does not know decodes
 * to `UNKNOWN` and renders as the words "New notification" — no sender, no
 * icon, no headline. The deep link and the priority band still work, because
 * the server composes both, so nothing looks broken from here. That is what
 * makes it easy to ship: it has now happened three times.
 *
 * The client has a list of its own, and it kept passing while the drift was
 * live — a list only guards the moment somebody remembers to edit it, and the
 * person adding a type is over here, not over there. So the reminder lives
 * where the change is made.
 *
 * **If this test fails, that is the point.** Add the value below, and in the
 * same change add it to all five of these on the client:
 *   - `notifications/data/models/notification.dart` — `NotificationModelType`
 *   - `notifications/domain/enums/notification_type.dart` — `NotificationType`
 *   - `notifications/data/mappers/notification_mapper.dart` — a mapper arm
 *   - `notifications/presentation/widgets/notification_visuals.dart` — an icon
 *   - `notifications/presentation/widgets/notification_tile.dart` — a label,
 *     and a tile if the row should show more than a headline
 * plus a string in `notifications_en.i18n.json` and the matching entry in
 * `test/features/notifications/notification_mapper_test.dart`.
 */
class NotificationTypeContractTest {
    @Test
    fun `every type the server can send is accounted for`() {
        // Composition, not order: grouping the enum by domain or tidying it
        // alphabetically changes nothing about what the client has to know.
        assertThat(NotificationType.entries.map { it.name })
            .containsExactlyInAnyOrder(
                "INVITE_TO_GAME",
                "GAME_ACCEPTED",
                "GAME_DECLINED",
                "FRIENDSHIP_REQUESTED",
                "FRIENDSHIP_ACCEPTED",
                "FRIENDSHIP_REMOVED",
                "FRIENDSHIP_DECLINED",
                "FOLLOWED",
                "TRIBUNAL_VERDICT",
                "TRIBUNAL_CASE_OPENED",
                "TRIBUNAL_APPEAL_DECIDED",
                "FAIRPLAY_REFUND_PAID",
                "FAIRPLAY_VERDICT_OVERTURNED",
                "TOURNAMENT_GAME_READY",
                "TOURNAMENT_PRIZE_WON",
                "AUTO_WITHDRAWAL_FILED",
                "AUTO_WITHDRAWAL_APPROVED",
                "AUTO_WITHDRAWAL_PAUSED",
                "YOUR_MOVE",
                "TOURNAMENT_STARTING",
                "GAME_STAKE_WON",
                "GAME_STAKE_LOST",
                "DEPOSIT_CREDITED",
                "RESPONSIBLE_LIMIT_RAISED",
                "RESPONSIBLE_BREAK_ENDED",
                "SPONSOR_INVITE",
                "SPONSORSHIP_SETTLED",
                "DIRECT_MESSAGE",
                "KYC_APPROVED",
                "LOBBY_GAME_OUTBID",
                "KYC_REJECTED",
                "PUZZLE_PAYOUT_CREDITED",
                "PUZZLE_PAYOUT_REFUSED",
            )
    }
}
