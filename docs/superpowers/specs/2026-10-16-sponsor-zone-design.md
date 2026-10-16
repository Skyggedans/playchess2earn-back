# Sponsor zone — closing the report

**Date:** 2026-10-16
**Repos:** `playchess2earn-back` (sponsor, tournament, money; migrations V141–V143; E2E stack and seed),
`playchess2earn` (sponsor feature, tournament page, router, admin page, Patrol E2E)
**Source:** the `sponsor` deep progress report (artifact cf2cfb0a, 85 %), checked against
`design/sponsor-{page,promo,flow,system,system2}.jsx` and the code at front `7f3a5b18` / back `88a57915`.
**Wire contract:** `.superpowers/sdd/https-claude-ai-code-artifact-cf2cfb0a-partitioned-puddle/contract.md`
(both sides code against it; this spec says why and where).

## Context

Every screen of the zone (brand page, packages showcase, sponsored launch, brand cabinet with the campaign
builder) runs on real data. What is missing:

- **Missions are not live.** A player sees progress only after a reload.
- **The team cannot be changed from the app.** The API exists (`SponsorBrandController.kt:215-242`); no UI calls it.
- **The mission catalog is not on the showcase.** It lives only behind `/brands/mission-templates` (signed in).
- **Launch lies on failure.** `brand_launch_page.dart` shows "not found" for any brand error, "Start a campaign"
  while campaigns are still loading or failed, and lets the organizer submit before the budget has loaded.
- **Two of five compliance gates work** (category, play integrity). Event class (2) and player consent (4) do not
  exist; money (5) is enforced but never shown while composing.
- **The showcase sells one tier of three.** Series Partner is "Talk to us", and a campaign does not record a package.
- **The cabinet lacks** picking existing events, inline gate checks, a money statement and an admin page.

Recon corrections the plan already absorbed: the own-topic STOMP rule `/topic/user/{id}/**` already covers a
missions topic (only a test row is needed); play integrity is already a closed enum with a CHECK
(`MissionTemplate`), so the comments at `SponsorCategory.kt:6-12` and `SponsorDtos.kt:196` are stale;
`NO_BILLING_MEMBER` is unreachable in normal operation; `MissionService.create` does not check that an
event-scoped mission's tournament exists and belongs to the campaign (a Bug).

## Owner decisions (2026-10-16)

- **Scope:** the report's priorities plus every gap. No breadcrumbs (standing rule: no in-app back links).
- **Gate 2:** a "Youth event" flag in the wizard; event class YOUTH / RATED / CASUAL. Youth: no money missions and
  only brands of an ALLOWED category. Rated: only NON_PLAY / OFF_BOARD templates (already true) and nothing on the
  board (nothing is placed on the board today).
- **Gate 4:** new consent purposes `WINNER_BADGE` and `NAME_IN_MEDIA`; prize-winners of a sponsored event opt in
  after the final, timestamped; the brand sees in its cabinet whom it may name.
- **Planned stays planned:** board watermark, "Presented by" bar, winner badge placement, brand puzzle; templates
  "champion prediction" and "share your card"; RAFFLE and BADGE rewards. The `planned` chip stays honest.
- **Billing:** a statement of the brand's money from the ledger, filtered by campaign, exportable as CSV. No
  numbered invoices.
- **Package:** written onto the campaign (`package_id`) and sets the budget floor. Series Partner: ≥ ◎2,500, a
  30-day term (`ends_at`), self-serve. No subscription; "month" means the campaign term.
- **Picking events:** only the brand's own upcoming events that are in no campaign; multi-select with audience;
  "+ New event" opens the wizard. Showcase step 3 is "Pick or launch events".
- **Admin:** a minimal `/admin/sponsors` for ADMIN: brands waiting for review (verify / reject) and quizzes waiting
  for review (approve / reject with a note). `QUIZ_NOT_REVIEWED` joins the client enum.
- **Out:** KYB and trust score. A human still verifies a brand, now through the UI.

## Controller decisions (binding)

- **Brand page:** pieces of variant C inside variant A — a featured live block ("LIVE NOW", big pool, Watch /
  Join now), a big-numbers row (2×2 on a phone), a separate "Recent results" card, a wide CTA at the bottom, the
  heading "Tournaments by <brand>".
- **Register a brand from wizard step 4:** opens the existing register dialog. A brand that is not VERIFIED cannot
  fund (`SponsorTournamentAdapter.kt:46` → `NOT_ALLOWED`), so the step shows its status and offers credit-only with
  the new brand's name and accent prefilled.
- **"Step 1 — lobby":** unchanged; the rail's first dot is the brand-side entry.
- **Attaching an existing event:** a `SponsorCampaignEvent` with `boost = 0`. The event's escrow stays under
  `REF_TOURNAMENT` on its funder; the campaign's budget and settlement do not change. Money never moves between
  references (`MoneyService.REF_SPONSORSHIP`). The link exists for event-scoped missions and reporting.
- **Missions vs youth:** a campaign with any CASH mission refuses a youth event; a CASH mission cannot be added to a
  campaign holding a youth event; launch re-checks with the blocker `YOUTH_MONEY_MISSION`.
- **Fund pushes** go only to holders of open claims (ACTIVE / CLAIMABLE) on that mission. No public topic: the
  anti-farm rule (`MissionController.kt:31-34`) forbids showing missions to players who cannot earn them.

## S1. Live mission events

**Backend.** `MissionService` (`MissionService.kt:53`) gains an `ApplicationEventPublisher` and publishes
`StompSendToUserEvent(userId.toString(), "/missions", MissionPushDto)`. Delivery is after commit, best-effort,
through `AfterCommitListener.onStompSendToUser` (`AfterCommitListener.kt:83`) → `StompPushes`; a rolled-back
transaction sends nothing. Each publish is the **last statement after the save it describes**: `record` swallows a
per-mission failure (`runCatching`, `MissionService.kt:90`) and commits the rest, so an event published before a
failure would announce a save that never happened.

| Kind | When | To |
|---|---|---|
| `PROGRESS` | `advance` (`:470`) saved ACTIVE with higher progress | the player |
| `CLAIMABLE` | `advance` saved CLAIMABLE | the player |
| `PAID` | `claim` (`:103`) after `markPaid` + `pay` | the player |
| `FUND` | after a successful `promise` (`:563`), after `markExhausted` (`:500`), after `close` (`:341`) | every other holder of an open claim on that mission |

No FUND after `pay`: paying moves `committed` to `paid` and leaves `available` (`SponsorMission.kt:133`)
unchanged, so it would repeat the same numbers to every holder. `close` sends FUND with `ended = true` so a client
drops rows whose claims just expired (otherwise a Claim button would 409). Holders come from one query,
`SponsorMissionClaimRepository.openHolderIds(missionId)` (state in ACTIVE, CLAIMABLE), minus the actor.

**Frontend.**
- `sponsor/data/datasources/mission_topics.dart`: `MissionTopics.user(int id) => '/topic/user/$id/missions'`, with a
  destination test like `tournament_topics.dart`.
- `MissionRealtimeDatasource` and Freezed `MissionPushModel` (`kind` with `unknownEnumValue: unknown`; an unknown
  kind is ignored).
- `myMissionClaims` (`sponsor_provider.dart:265`) becomes the class `MyMissionClaimsNotifier`; riverpod_generator
  strips "Notifier", so the provider stays `myMissionClaimsProvider` and `MissionCardBlock` keeps compiling.
  Pattern: `tournaments_provider.dart:238-264` — `ref.listen` on the push stream registered **before** the REST
  await, watched on `currentUserProvider` so signing in starts listening. Merge: PROGRESS / CLAIMABLE upsert by
  `claimId`; PAID replaces the row with state PAID and keeps it until the provider is disposed; FUND updates
  `fundLeft`/`fundTotal`/`exhausted` on every row of `missionId`; FUND with `ended` drops that mission's non-PAID rows.
- Claim goes through a new `ClaimMissionUseCase` (today `mission_card_block.dart:54` calls the repository). After
  PAID: toast, and `ref.invalidate(walletBalanceProvider)` through `wallet/integration/providers.dart`.
- The Claim button pulses (opacity 1→0.6, 1.2 s) unless `MediaQuery.disableAnimations`.
- A failed load shows a compact `PfError` with Retry instead of nothing (signed out still renders nothing).
- Copy: toast `+◎{amount} to your balance` (CASH), `Code {code} is yours` (PROMO_CODE); paid row `✓ paid`;
  error `Couldn't load your missions` / `Retry`.

**Tests.** Back: `MissionServiceTest` — one test per transition asserts the published event and payload with a
recording publisher (PROGRESS, CLAIMABLE, PAID, FUND after promise to other holders only, FUND exhausted, FUND
ended on close, no FUND after pay, no event when `advance` ends early); `MissionPushAfterCommitTest` — a rolled-back
transaction delivers nothing to `StompPushes`; `WebSocketMessageAuthorizationTest` OWN list (`:355`) gains
`/topic/user/7/missions`. Front: `mission_topics_test`, `mission_push_model_test` (unknown kind),
`my_mission_claims_notifier_test` (upsert, PAID kept, FUND fans out, ended drops, push before REST is kept),
`mission_card_block_test` (toast + wallet invalidated after claim; reduced motion → no pulse; error → PfError).

## S2. Brand team

**Backend.** No change unless a defect turns up. Members endpoints stay as they are (contract, "Members").
`GET /players?search=` is `permitAll` (`WebSecurityConfig.kt:130`) and answers a signed-in caller too.

**Frontend.**
- `BrandApi` / `SponsorRepository`: `addMember(slug, nickname, role)`, `changeRole(slug, userId, role)`,
  `removeMember(slug, userId)`, `setBilling(slug, userId)`, each returning `Brand`; one use case each; a
  `BrandTeamController` writes the returned `Brand` into `brandProvider(slug)` (`state = AsyncData`), no refetch.
- `players/integration/players_adapter.dart` (new): `searchPlayerNicknames(Ref, String query)` →
  `List<PlayerSuggestion{nickname, avatarUrl}>`, using the players feature's `GetPlayersUseCase` with
  `search`, size 8, debounced 250 ms in the dialog, only from 2 characters.
- `BrandMembersBlock` for OWNER (`myRole == owner`): "Add member" opens `MemberAddDialog` (nickname field with
  suggestions, role picker); each row has a menu: role submenu, "Make billing", "Remove". Other roles keep the
  read-only list.
- Server 4xx messages show inside the dialog / as a snackbar verbatim (they are the server's own sentences).
- The launch blocker `NO_BILLING_MEMBER` text links to the team block (scroll + highlight).
- Copy: `Add member`; dialog `Add a team member`, `Nickname`, `Start typing a player's nickname`,
  `No player with that nickname`, `Role`, `Add`, `Cancel`; menu `Change role`, `Make billing`, `Remove`; disabled
  billing tooltip `Only an Owner or Finance member can hold the budget`; confirm `Remove {nickname}?` /
  `They lose access to {brand} at once.` / `Remove`; blocker link `Set a billing member in Team`.

**Tests.** Front: `brand_members_block_test` (owner sees Add + menu; analyst sees none; billing disabled for
Manager/Analyst with tooltip; remove asks to confirm; server 409 text shown), `member_add_dialog_test`
(suggestions after 2 chars, picks role, sends nickname), `brand_team_controller_test` (returned Brand replaces state).

## S3. Mission catalog on the showcase

**Backend.**
- `GET /sponsors/mission-templates`, anonymous, in `SponsorController` (delegates to `MissionCatalog.templates()`).
  The `permitAll` GET matcher goes **before** `/sponsors/{slug}` (`WebSecurityConfig.kt:233-236`), and
  `mission-templates` joins `SponsorProperties.slugReserved` (`SponsorProperties.kt:113`) so no brand slug can
  shadow it.
- `SponsorMissionTemplateDto` gains `trigger` (`MissionTemplate.source.name`), `reward` (`PROMO_CODE` when
  `paysCode`, else `CASH`) and `capPerPlayer` (1 — the create default; caps are the brand's choice).
  `/brands/mission-templates` returns the same DTO.

**Frontend.** `MissionCatalogBlock` on `/sponsors`: five groups with the mockup colours (`c1`…`c5` of
`sponsor-system.jsx:124`) keyed by `category` (PRESENCE, AUDIENCE, SKILL, BRAND, ADVOCACY); a row shows the
template title (existing `mission_labels.dart`), the trigger as code (`TOURNAMENT_FINISHED` → `tournament.finished`:
lower-case, first `_` → `.`), and `{reward} · {cap} / player`; unknown templates or categories are skipped;
loading skeleton; `PfError` with Retry. Shared `MissionBanList` ("✕ Never in the catalog") with the three reasons
of `sponsor-system.jsx:147-151`, on the showcase and in `mission_add_dialog` instead of the one-liner.
Copy: `Mission catalog`, `Typed templates: a brand sets the budget and caps, never what is measured.`, groups
`Presence`, `Audience`, `Skill · off-board`, `Brand actions`, `Advocacy`; rewards `◎ cash`, `promo code`; ban head
`✕ Never in the catalog — missions that change how people play`; error `Couldn't load the catalog`.

**Tests.** Back: `SponsorControllerTest` (anonymous 200 with the new fields), `WebSecurityConfigTest` row for
`GET /sponsors/mission-templates` anonymous, `SponsorSlugGeneratorTest`/`SponsorServiceTest` (`mission-templates`
reserved). Front: `mission_catalog_block_test` (groups, trigger code, skip unknown, retry), `mission_ban_list_test`.

## S4. Honest launch states and flow gaps

All in `brand_launch_page.dart` and its widgets.
- **Brand:** `ApiException` 404 → `NotFoundPage`; anything else → `PfError` + Retry (`ref.invalidate(brandProvider)`).
- **Campaigns:** loading → spinner in the campaign field; failure → `PfError` + Retry; "Start a campaign" only when
  the list loaded and is empty.
- **Budget:** while loading or failed, "Continue" is disabled; failure → Retry. Without a budget no ceiling is
  dropped (today a missing budget lets any amount through).
- **Money field:** `WizardMoneyInput` (`tournaments/presentation/widgets/wizard/wizard_atoms.dart:193`) moves to
  `features/shared/presentation/widgets/money_input.dart` as `MoneyInput` with an `errorText`, exported from
  `shared/integration/widgets.dart`; the wizard and the launch page both use it. Min / max / campaign-left are
  checked as the user types; the balance check applies only when the viewer is the billing member (their own
  `walletBalanceProvider`); anyone else's balance is the server's to judge (`SPONSOR_INSUFFICIENT_FUNDS`).
- **Rail (7 dots, `launch_stepper.dart`):** passed dots are tappable (dot 2 → back to the pre-flight, dots 3–6 →
  `TournamentWizardStep` via the create controller), future dots are inert; `Semantics(button:, label:)` and keys
  `launch-rail-step-{1..7}`.
- **Wizard step 4:** link "Register a new brand" → `showBrandRegisterDialog`; afterwards the step shows the new
  brand with its status chip and offers credit-only (free-text `sponsorName` + `sponsorAccent`, no `sponsorId`).
- **Visibility map (`brand_visibility_map_block.dart`):** a node "Create wizard — step 4"; the hub node shows the
  verified mark, industry, three totals (added to pools, events, players reached) and the brand's event rows.
- Copy: `Couldn't load this brand`, `Couldn't load campaigns`, `Couldn't load the brand's budget`, `Retry`;
  field errors `At least ◎{min}`, `At most ◎{max} per event`, `This campaign has ◎{left} left`,
  `More than your balance (◎{balance})`; rail label `Step {n} of 7: {name}, {done|current|upcoming}`; step 4
  `Register a new brand`, `{brand} isn't verified yet, so it can't fund this event. Run it credit-only: the name and
  colour go on the event, and no money moves.`, `Use credit-only`, status chips `Draft`, `Pending review`;
  map node `Create wizard — step 4` / `Attach the brand while creating an event`.

**Tests.** Front: `brand_launch_page_test` (404 → NotFound; 500 → PfError + retry; campaigns loading/failure/empty;
budget loading disables Continue; budget failure → retry), `money_input_test`, `launch_stepper_test` (passed dot
tappable, future inert, semantics), `wizard_step4_register_test`, `brand_visibility_map_block_test`.

## S5. Gates 2 and 4, inline checks

### Event class (gate 2)

**Backend.**
- **V141:** `tournaments.youth BOOLEAN NOT NULL DEFAULT FALSE`. `Tournament.youth` (+ `copy()`),
  `TournamentCreateDto.youth: Boolean = false`, and in the tournament root package `enum class EventClass { CASUAL,
  RATED, YOUTH }` with `Tournament.eventClass` = youth → YOUTH, else `rated` → RATED, else CASUAL. Exposed as `youth`
  + `eventClass` on `TournamentCardDto` / `TournamentDetailDto` (`TournamentMapper.kt:62,119`) and as `eventClass`
  (+ `youth`) on `SponsorTournamentRow` (`TournamentQueryService.kt:542`) → `SponsorTournamentRowDto`
  (`SponsorMapper.kt:174`).
- **`SponsorGates`** (new `@Component` in sponsor; depends on `SponsorMissionRepository`,
  `SponsorCampaignEventRepository`, `TournamentQueryService` only, so no cycle): `youthRefusal(sponsor,
  campaignId?)` → `YOUTH_CATEGORY` when `sponsor.category.policy != ALLOWED` (note `Sponsor.canSpend` lets a VERIFIED
  RESTRICTED brand spend — youth needs this separate check), `YOUTH_MONEY_MISSION` when the campaign has a CASH
  mission; `cashMissionRefusal(campaignId)` → `YOUTH_MONEY_MISSION` when the campaign holds a youth event;
  `youthMoneyClash(campaignId)` for the launch blocker and the checks. Wired into:
  1. `MissionService.create` (`:239`), for a CASH template → 409 `SPONSOR_YOUTH_MONEY_MISSION`.
  2. `SponsorTournamentAdapter.resolveFunding` (`:37`): `SponsorPort.resolveFunding` gains `youth: Boolean`
     (`TournamentService.kt:530` passes `dto.youth`); new `SponsorFundingRefusal.YOUTH_CATEGORY` /
     `YOUTH_MONEY_MISSION`, checked after the actor and billing checks (a stranger still gets `NOT_ALLOWED`), mapped
     in `TournamentService.resolveSponsorFunding` to 403 `SPONSOR_YOUTH_CATEGORY` / `SPONSOR_YOUTH_MONEY_MISSION`
     (403 like its siblings: the request is not theirs to make as it stands).
  3. Attach (S6).
  4. `launchBlockers` (`SponsorCampaignService.kt:367`): `YOUTH_MONEY_MISSION`, 409 in `refuse`.
- **Bug (Mission scope):** `MissionService.create` refuses an event-scoped mission whose `tournamentId` is not a
  `SponsorCampaignEvent` of this campaign → 400 `That event is not in this campaign`. Missions can only be bought in
  DRAFT, and before S6 nothing could attach an event to a draft, so the only event-scoped missions ever created
  named unattached events. This fix and S6 ship in the same wave.
- `SponsorCategory.kt:6-12` and `SponsorDtos.kt:196` comments are rewritten (gates 1–3 ship, 4 ships here, 5 is
  the escrow path).

**Frontend.** Wizard rules step: switch "Youth event" with a hint; the draft sends `youth`; the review step lists
it; the two new codes get sentences. `EventClassChip` (Casual / Rated / Youth) on sponsor event rows
(`sponsor_event_row.dart`, `campaign_event_row.dart`, available events) and the tournament page header. Copy:
`Youth event`, `For junior players: only brands we carry for all ages, and no money missions.`, chips `Casual`,
`Rated`, `Youth`; errors `{brand} can't sponsor a youth event: its category is not carried for all ages.`,
`This campaign pays money missions, so it can't take a youth event.`

### Media consents (gate 4)

**Backend.**
- **V143** widens `sponsor_consents_purpose_check` to `NEWSLETTER, WINNER_BADGE, NAME_IN_MEDIA` (drop + add, like
  V136). `SponsorConsentPurpose` (`SponsorConsent.kt:145`) gains both; `shares`: WINNER_BADGE →
  `nickname,avatar,placing`, NAME_IN_MEDIA → `nickname,placing`. Wording is snapshotted as today, versioned by a new
  `sponsor.media-consent-text-version` (default `2026-10-17`, see Texts).
- **Per brand, not per campaign:** the unique key is `(user_id, sponsor_id, purpose)`; a re-grant writes a fresh
  timestamp and `campaign_id` on the same row, as `SponsorConsentService.grant` does. The text therefore says
  "events it sponsors".
- **Not paid, not flagged:** no mission, no signal, and not behind `consent-missions-enabled` (that flag exists for
  consent bought with a reward).
- **Eligibility:** the caller has `TournamentPlayer.place != null && prize > 0` on a settled tournament
  (`settledAt != null`) that is a `SponsorCampaignEvent` of the campaign. New root-package read
  `TournamentQueryService.prizePlaceOf(tournamentId, userId): TournamentPrizePlace?(place, prize)`.
- Endpoints: `GET /missions/media-consents?tournamentId=` (offers, `[]` when not eligible), `POST
  /missions/media-consents {campaignId, purpose}` (404 when not eligible, 400 for another purpose). Withdrawal is the
  existing `DELETE /missions/consents/{consentId}`.
- `GET /brands/{slug}/consents` keeps dropping withdrawn rows and now carries `nickname` and `campaignId` (today the
  brand learns that somebody agreed, not who).
- Texts: WINNER_BADGE `You agree that {brand} may show your nickname, avatar and placing on a winner badge for events
  it sponsors on PlayChess2Earn. Nothing is paid for this. You can withdraw at any time from your consents, and you
  drop off {brand}'s list of who agreed at once.`; NAME_IN_MEDIA `You agree that {brand} may name you, with your
  nickname and placing, in its own posts and press about events it sponsors on PlayChess2Earn. Nothing is paid for
  this. You can withdraw at any time from your consents, and you drop off {brand}'s list of who agreed at once.`
  Nothing notifies a brand of a withdrawal (the row is stamped and the brand list stops naming the person), so the
  sentences, the NEWSLETTER one included, no longer say "{brand} is told when you do"; both text versions
  (`sponsor.consent-text-version` and `sponsor.media-consent-text-version`) are `2026-10-17`, and rows granted on the
  earlier wording keep the sentence they snapshotted.

**Frontend.** `MediaConsentCard` on the tournament page (rail, under the sponsor card) when offers are non-empty:
two rows, Allow / Withdraw; `BrandConsentsBlock` in the cabinet grouped by purpose. Copy: `Let {brand} name you`,
`You placed #{place}. {brand} sponsored this event and asks before it names any winner.`, `Winner badge`,
`Name in media`, `Allow`, `Withdraw`, `Allowed {date}`, `Nothing is paid for this. You can withdraw any time in
Settings → Consents.`; cabinet `Who you may name`, `Newsletter`, `since {date}`, `Nobody yet. Winners are asked after
each event ends.`

### Inline checks

`SponsorCampaignDto.checks` is computed on the detail GET only (like `launchBlockers`; the list would need a
balance per campaign). One row per gate, in order:

| Gate | PASS | WARN | BLOCK |
|---|---|---|---|
| 1 category | `CATEGORY_ALLOWED` | `CATEGORY_RESTRICTED` | `CATEGORY_BLOCKED` |
| 2 event class | `EVENT_CLASS_OK` | — | `YOUTH_MONEY_MISSION`, `YOUTH_CATEGORY` |
| 3 play integrity | `INTEGRITY_OK` (closed enum) | — | — |
| 4 consent | — | `WINNERS_OPT_IN` (always) | — |
| 5 money | `ESCROW_COVERED` (draft), `ESCROW_HELD` (live/closed) | `BOOSTS_NOT_COVERED`, `MONEY_OFF` | `FEE_NOT_COVERED`, `NO_BILLING_MEMBER` |

Gate 5 in DRAFT: billing balance ≥ fee + mission budget → PASS, also ≥ + prize-boost budget → else WARN
`BOOSTS_NOT_COVERED` (boosts are escrowed per event at create, not at launch). `MONEY_OFF` when
`sponsor.enforce && money.enforce` is false. Front: `CampaignChecksBlock` on the campaign page (builder frame 2).
Copy per code: `Carried at every event.` / `Verified by hand; not for youth events.` / `We don't carry this
category.` / `No youth event clashes with money missions.` / `A youth event can't run money missions. Remove the
money missions or the youth event.` / `Youth events take only brands we carry for all ages.` / `Every mission is
non-play or off-board.` / `Winners must opt in before the brand names them.` / `The billing member's balance covers
the fee and mission budget.` / `Held in escrow since launch.` / `Fee and missions are covered; prize boosts are held
per event as you create them.` / `Brand money is switched off; nothing is held.` / `The billing member's balance
can't cover the fee and mission budget.` / `Nobody is set to be billed.`; statuses `Pass`, `Warning`, `Blocked`.

**Tests.** Back: `V141`/`V143` in `FreshDatabaseMigrationTest`; `EventClassTest`; `SponsorGatesTest` (each
refusal, RESTRICTED-but-verified brand refused for youth); `SponsorTournamentAdapterTest` (youth refusals after
NOT_ALLOWED); `TournamentServiceTest` (403 codes, nothing escrowed); `MissionServiceTest` (CASH into youth campaign
409; PROMO_CODE allowed; event not in campaign 400); `SponsorCampaignServiceTest` (blocker order, checks per gate);
`SponsorConsentServiceTest` (offers only for a paid place on a settled campaign event; grant upsert; brand list has
nickname, drops withdrawn; not gated by the flag). Front: `youth_switch_test`, `event_class_chip_test`,
`media_consent_card_test`, `brand_consents_block_test`, `campaign_checks_block_test`.

## S6. Campaign builder: picking events

**Backend.**
- `GET /brands/{slug}/events/available?campaignId=` (VIEW): the brand's SCHEDULED events (`sponsor_id` = brand, any
  visibility) in no campaign, soonest first, capped at `SPONSOR_ROW_LIMIT`. New root-package read
  `TournamentQueryService.scheduledRowsForSponsor(sponsorId)`; sponsor filters out ids present in
  `sponsor_campaign_events`. `blockedReason` is computed against `campaignId`: `YOUTH_MONEY_MISSION`,
  `YOUTH_CATEGORY`, `CAMPAIGN_CLOSED` (not DRAFT and not taking events), else null.
- `POST /brands/{slug}/campaigns/{id}/events {tournamentIds}` (SPEND, like editing a campaign): DRAFT, or LIVE and
  `takesEvents`. All-or-nothing. Takes `PESSIMISTIC_WRITE` on the brand's `sponsors` row (find → lock → refresh, as
  EG-507) before re-checking availability: the unique key `uq_sponsor_campaign_events_tournament` would otherwise
  decide a race between two campaigns, and a caught violation still fails the commit. Rows: `boost = 0`,
  `escrowedAt = null`. Nothing calls `commitBoost`; `ck_sponsor_campaigns_committed` is untouched.
- `DELETE /brands/{slug}/campaigns/{id}/events/{tournamentId}` (SPEND): DRAFT only; refused while a mission of this
  campaign names the event (409 `SPONSOR_EVENT_HAS_MISSIONS`).
- **Settlement with `boost = 0`** (`SponsorSettlementListener.kt:67-85`): the receipt is written as today, with the
  campaign id; the campaign event's `paidAmount`/`refundedAmount` and the campaign's `spentBoost`/`refundedBoost`
  are changed **only when `attached.boost > 0`**. Writing them for a zero row violates
  `ck_sponsor_campaign_events_settled (paid + refunded <= boost)`, rolls back the receipt and dead-letters the event
  after five resubmissions (EG-510). `completeIfSettled` is still called.
- **Zero-amount events never get a receipt:** `publishSponsorSettled` returns when `sponsorAmount <= 0`
  (`TournamentSettlementService.kt:345`), and with money off every brand event is zero. `settledIds`
  (`SponsorCampaignService.kt:355`) treats an attached event as settled when a receipt exists **or** its tournament
  is COMPLETED/CANCELLED with `sponsorBoost == 0` (one `rowsByIds` call). Completion for those is picked up by the
  sweep in S7.

**Frontend.** `CampaignEventsBlock` gains "Add events" → `AvailableEventsDialog` (multi-select: name, time
control, start, players, class chip; a row with `blockedReason` is dimmed with its reason) and "+ New event" →
`BrandLaunchRoute(slug, campaign: id)`; in DRAFT each row has "Remove from campaign". Copy: `Add events`,
`Add your events`, `Your upcoming events that aren't in a campaign yet.`, `{n} players`, `youth · money missions
blocked`, `youth · category not carried for all ages`, `campaign closed to new events`, `No upcoming events to add.
Create one with + New event.`, `Add {n} events`, `+ New event`, `Remove from campaign`, `Remove this event's missions
first.`, `That event can no longer be added. Reload the list.`

**Tests.** Back: `SponsorCampaignEventsTest` (available excludes other brands, non-scheduled, attached; blocked
reasons; attach all-or-nothing; 409 not available; DRAFT/LIVE only; detach DRAFT only; detach with mission 409;
concurrent attach of one event to two campaigns → one wins); `SponsorSettlementListenerTest` (boost 0: receipt
written, no CHECK violation, spent/refunded unchanged, completion called); `SponsorCampaignServiceTest` (zero-amount
cancelled event counts as settled). Front: `available_events_dialog_test`, `campaign_events_block_test`.

## S7. Package on the campaign, Series self-serve

**Backend.**
- **V142:** `sponsor_campaigns.package_id VARCHAR(32) NULL`, `ends_at TIMESTAMP NULL` (TIMESTAMP like
  `funded_at`/`settled_at`; the entity maps `java.util.Date`). `SponsorCampaign` + `copy()` carry both.
- `SponsorPackage` gains `minBudget: BigDecimal?` and `periodDays: Int?`; defaults: event `minBudget 500`, series
  `minBudget 2500`, `periodDays 30`, `selfServe = true` (`SponsorProperties.kt:135-170`). Series' feature
  "Branded Puzzle of the Day" (a planned placement) is replaced by "Puzzle missions for your players" and
  "30-day campaign term": a self-serve tier must not sell what does not exist.
- `SponsorCampaignCreateDto.packageId: String?` — unknown or not self-serve → 400 `That package is not sold
  self-serve`. The package is fixed at create: `SponsorCampaignUpdateDto` replaces every field it carries, and an
  older client would wipe a field it never sent.
- Launch: blocker `BELOW_PACKAGE_MINIMUM` (after `BUDGET_ABOVE_MAX`) when prize boost + missions < `minBudget`; 400
  in `refuse`. A package with `periodDays` sets `ends_at = launch + periodDays`.
- `SponsorCampaign.takesEvents(now)` = LIVE and (`endsAt == null || now < endsAt`). Used by `attachEvent` (`:247`),
  `remainingBudget` (`:271`, so the create path answers `SPONSOR_CAMPAIGN_NOT_LIVE`) and attach (S6).
- **Term:** `completeIfSettled` (`:288`) returns while `endsAt` is in the future; once past it completes the
  campaign when every attached event is settled, **including when there are none** (a Series campaign with no
  events would otherwise hold its fee and mission money forever). `SponsorCampaignTermSchedule` (new, hourly,
  `@SchedulerLock` with `@lockWindows` like `MissionWatchSchedule`) calls `completeIfSettled` for every LIVE campaign.
  Campaigns without `ends_at` keep today's rule (complete on the last receipt).

**Frontend.** `onStart(tier)` (`sponsors_page.dart:59`) → `BrandsRoute(package: tier.id)` (`/brand?package=`).
The guard must keep the query: `router.dart:125` decides on `state.matchedLocation` (no query) and `:99` builds
`SignInRoute(from: location)` from it; pass `state.uri.toString()` as `from`, keep `matchedLocation` for
`_requiresAuth`. `BrandsPage` with `package`: no brand → register dialog then the campaign dialog; one brand →
campaign dialog; several → pick a brand, then the dialog. `campaign_edit_dialog` shows the package chip and checks
the minimum as the user types; the campaign page shows package and term. Step 3 caption: `Pick or launch events`.
Copy: `Series Partner · from ◎2,500 · 30 days`, `Event Sponsor · from ◎500`, `{package} starts at ◎{min}: prize
boosts plus missions.`, `{package} · {days} days`, `Ends {date}`, blocker `Below the package minimum: raise the budget
to ◎{min}.`

**Tests.** Back: `V142` migration; `SponsorCampaignServiceTest` (create refuses non-self-serve; blocker; ends_at set
at launch; no events after ends_at; completes after ends_at with no events; not before); `SponsorTournamentAdapterTest`
(ended campaign → `CAMPAIGN_NOT_LIVE`); `SponsorCampaignTermScheduleTest`; `SponsorServiceTest` (packages DTO).
Front: `resolve_redirect_test` (from keeps `?package=series`), `brands_page_package_test` (three branches),
`campaign_edit_dialog_test` (chip, minimum), `packages_block_test`.

## S8. Brand page

Frontend only. `FeaturedLiveBlock`: the first live row; pill `LIVE NOW` with a pulsing dot (static under reduced
motion), big pool, `{tc} · ends in {duration} · {n} players`; Watch → `TournamentRoute`; Join now → join through a
new `tournaments/integration/tournaments_adapter.dart` (`joinTournament(Ref, id)`); a guest goes to sign-in with
`from`; no button when the viewer has joined or late join is closed (`Tournament.isJoined`, `isLateJoinOpen` from
`tournamentProvider(id)`). `BrandStatsBlock` gets a `big` layout (one row ≥ tablet, 2×2 on a phone). Past rows move
to a "Recent results" card. `BecomeSponsorCtaBlock(variant: wide)` at the bottom. Events heading
`Tournaments by {brand}`. Copy: `LIVE NOW`, `Watch`, `Join now`, `Recent results`, `Tournaments by {brand}`.

**Tests.** `featured_live_block_test` (no live → nothing; joined → no Join; guest → sign-in), `brand_stats_block_test`
(big layout, 2×2 under 600 px), `sponsor_page_test` (recent results card, heading, wide CTA).

## S9. Admin page, quiz enum, payouts on the event page

**Backend.** `GET /admin/sponsors/pending` (ADMIN entry in `WebSecurityConfig`, next to `:297-320`): PENDING_REVIEW
brands, oldest first, with category, `submittedAt` (latest `SponsorAuditEvent.SUBMITTED`; there is no column) and
member count. `SponsorQuizDto` gains `brandSlug`/`brandName` (filled by `pending()` only). `SponsorMissionDto` gains
`quizStatus` (null for non-quiz missions), so the cabinet row needs no extra call.

**Frontend.** `AdminSponsorsRoute` `/admin/sponsors`; `/admin` joins `_requiresAuth` (`router.dart:17`); the page
renders `NotFoundPage` unless the user is ADMIN. The `User` entity has no roles today
(`user/domain/entities/user.dart:16` is commented out; `UserModel.roles` exists) → add `bool isAdmin`. A
`Sponsor review` item in `user_account_button.dart` for admins only. Two sections: brands (verify / reject with a
reason) and quizzes (questions with the correct option marked, approve / reject with a note); each action
invalidates its list. `CampaignBlocker.quizNotReviewed` + `belowPackageMinimum` + `youthMoneyMission`
(`sponsor_enums.dart:108`). Mission rows show the quiz status. `TournamentSponsorBlock` shows the payout line from
`GET /missions/summary` (through a `sponsor/integration` provider), rendered only when `paidTotal > 0 || closed`.
Copy: `Sponsor review`, `Brands waiting for review`, `Quizzes waiting for review`, `submitted {date}`, `{n} members`,
`Verify`, `Reject`, `Reason (kept in the audit log)`, `Approve`, `Note for the brand`, `Nothing waiting.`; blocker
`A quiz is waiting for platform review`; chips `Quiz: draft`, `Quiz: in review`, `Quiz: approved`,
`Quiz: rejected`; payout `◎{paidToday} paid today · ◎{paidTotal} to {players} players in total`, closed
`Missions ended · ◎{paidTotal} paid to {players} players`, caption `Event missions only.`

**Tests.** Back: `SponsorAdminControllerTest` (pending list, order, submittedAt, 403 for a player),
`WebSecurityConfigTest` row, `MissionServiceTest` (quizStatus). Front: `admin_sponsors_page_test` (non-admin →
NotFound; verify removes the row; reject sends reason), `campaign_blocker_test` (three new values),
`tournament_sponsor_block_test` (payout line, hidden at zero).

## S10. Statement

**How the ledger types brand money.** Under `Sponsorship`/campaign id, on `fundedByUserId`: launch writes one
`GAME_RESERVE` (−(fee + mission budget)); each mission payout writes `GAME_RESERVE_RELEASE` (+r) and
`SPONSORSHIP_SPEND` (−r) for the funder (`MoneyService.payFromReserve`, `:348`), and `MISSION_REWARD` for the player;
settlement writes `GAME_RESERVE_RELEASE` (+rest) and `SPONSORSHIP_FEE` (−due). Under `Tournament`/id, on
`sponsorFunderUserId`: `GAME_RESERVE` (−boost) at create; at settlement `GAME_RESERVE_RELEASE` (+everything that user
held) then `SPONSORSHIP_SPEND` (−paid), or `TOURNAMENT_LOSS` when the funder also owed organizer or entry money
(`TournamentSettlementService.kt:320`); on cancel only the release. Reserve and release types are shared with
organizer and entrant legs, so rows are selected per (reference type, reference id, user) and an event where the
funder also put up their own money is flagged `mixed`.

**Backend.**
- money: `MoneyService.ledgerFor(legs: Collection<LedgerLeg>, types: Set<BalanceTxType>, page, size)` with
  `LedgerLeg(referenceType, referenceId, userId)` and a projection `LedgerEntry(id, at, userId, nickname, type,
  amount, referenceType, referenceId)` in the money root package; newest first by `(created_at desc, id desc)`. money
  never imports sponsor.
- tournament: `TournamentQueryService.sponsorLedgerLegs(sponsorId, ids?)` →
  `SponsorLedgerLeg(tournamentId, name, funderUserId, mixed)` for events with a funder; `mixed` = funder is the
  organizer with `prizeFund > 0` or is an entrant.
- sponsor: `SponsorStatementService` (VIEW) builds legs (all campaigns, or one campaign plus its attached events),
  maps kinds 1:1 from rows: Sponsorship GAME_RESERVE → `CAMPAIGN_RESERVED`, GAME_RESERVE_RELEASE →
  `CAMPAIGN_RELEASED`, SPONSORSHIP_SPEND → `MISSION_PAID`, SPONSORSHIP_FEE → `FEE_CHARGED`; Tournament GAME_RESERVE →
  `BOOST_ESCROWED`, GAME_RESERVE_RELEASE → `BOOST_RELEASED`, SPONSORSHIP_SPEND or TOURNAMENT_LOSS → `BOOST_PAID`.
  Amounts are the signed ledger amounts, so the statement sums to the payer's net movement. A mission payout row
  names its campaign, not the mission: the ledger references the campaign only.
- `GET /brands/{slug}/statement?campaignId=&page=&size=` and `GET /brands/{slug}/statement.csv?campaignId=`
  (`text/csv`, header row, ≤ 5,000 rows).

**Frontend.** `BrandStatementBlock` in the cabinet: campaign filter, rows, `Load more`, `Download CSV` (authorized
Dio GET as plain text → `saveTextFile` from `core/utils/file_download.dart`). Copy: `Statement`, `All campaigns`,
`Date`, `What`, `Campaign / event`, `Paid by`, `Amount`, kinds `Campaign hold (fee + missions)`, `Released from
campaign hold`, `Mission reward paid`, `Platform fee`, `Prize boost held`, `Prize boost released`, `Prize boost paid
to winners`, footnote `* includes the payer's own money on this event`, `Load more`, `Download CSV`, `No money has
moved yet.`, `Couldn't load the statement`.

**Tests.** Back: `MoneyServiceLedgerForTest` (exact leg match; other users' and other types' rows excluded; order;
paging); `SponsorStatementServiceTest` (launch → CAMPAIGN_RESERVED; mission claim → release + MISSION_PAID; settle →
release + FEE_CHARGED; event escrow/settle; mixed; campaign filter; sum equals the payer's ledger total; ANALYST may
read); `SponsorBrandControllerTest` (CSV header and content type). Front: `brand_statement_block_test` (filter,
load more, CSV saved with the server's text, empty, error).

## E2E (Patrol web)

**Stack and runner.** `scripts/e2e-stack.sh` gains `E2E_SPONSOR_ENFORCE` → `SPONSOR_ENFORCE` (default false).
`tool/e2e_web.sh` (`:343-357`) accepts sponsor roles `visitor member owner campaign admin missions packages`; any
other word dies before the stack boots (as wallet does, `:272-276`); `missions`, `campaign` and `owner` boot with
`E2E_MONEY_ENFORCE=true` and `E2E_SPONSOR_ENFORCE=true`. `scripts/e2e-sponsor.sh <role>` keeps the base seed (black
owns and bills Nordwing E2E; upcoming, past, live events) and adds per role:

| Role | Extra seed |
|---|---|
| `visitor` | none |
| `member` | white FINANCE (today) |
| `missions` | black funded ◎2,000 (`e2e-fund.sh`); campaign "Nordwing Puzzle Week": past event attached by SQL (boost 0), missions M1 PUZZLE_STREAK threshold 2 ◎5 budget ◎100, M2 SOLVE_PUZZLE ◎2 budget ◎300, M3 FINISH_EVENT on the past event ◎5 budget ◎50 (all `minReputation 0`, `minAccountAgeDays 0`), launched; one PAID claim of black on M3 by SQL (display-only, for the payout line); white's `puzzle_stats` reset (no streak, nothing today); two unattempted mate-in-1 seed puzzles and white's `puzzle_ratings.rating` set to 2390, so `/puzzles/free` can only serve those two (band ±200 sits above the whole seed bank) |
| `owner` | white OWNER (SQL, accepted, confirmed e-mail asserted); black funded ◎1,000; "Nordwing Autumn Cup" (one SOLVE_PUZZLE ◎1 × 100) launched → reserve ◎110; DRAFT "Nordwing Quiz Drive" with a BRAND_QUIZ mission (codes pasted) whose quiz is submitted |
| `campaign` | white OWNER; black funded ◎5,000; DRAFT "Nordwing Series E2E" with `packageId: series`, prize boost ◎1,000, missions ◎400 (one SOLVE_PUZZLE); SCHEDULED youth event "Nordwing Juniors Open" created through the API with `youth: true` |
| `admin` | `user_roles` row ADMIN for white (roles are read from the database on every request, `JwtProvider.kt:109-120`); black registers and submits "Skyline E2E"; "Nordwing Quiz Drive" as in `owner`; white ANALYST on Nordwing (to read the campaign) |
| `packages` | none (white has no brand) |

| File | Marker | Asserts | Mutation that must turn it red |
|---|---|---|---|
| E1 `sponsor_page_test` (extended) | `sponsor visitor` | Featured LIVE NOW → Watch opens the live event; "Recent results" holds the past event; "Tournaments by Nordwing E2E"; on `/sponsors` the catalog groups and the ban list | `FeaturedLiveBlock` returns `SizedBox.shrink()` |
| E2 `sponsor_missions_test` | `sponsor missions` | White on the live event page; the test solves the served puzzle over HTTP as white (`POST /puzzles/free`, match `current.fen`, `POST /puzzles/sessions/{id}/move {ordinal 0, ply 0, uci}`); without reload rows "1 / 2" (M1) and a Claim (M2) appear; Claim → "✓ paid", toast `+◎2 to your balance`, balance pill +◎2, fund meter `398 / 400`; on the past event page the payout line and the opt-in card; Allow on Name in media → "Allowed" | `MyMissionClaimsNotifier` ignores pushes |
| E3 `sponsor_team_test` | `sponsor owner` | White makes self billing → black to ANALYST → removes black → adds black back by nickname suggestion as MANAGER; the statement shows `Campaign hold (fee + missions)` −◎110 paid by black; "Nordwing Quiz Drive" shows `A quiz is waiting for platform review` | `searchPlayerNicknames` returns `[]` |
| E4 `sponsor_campaign_test` | `sponsor campaign` | Checks block on the draft; Add events: Juniors Open dimmed `youth · money missions blocked`, Weekly Arena #12 attached; Launch shows the package-minimum blocker; prize boost → ◎2,100 → Launch → LIVE with "Ends {date}"; "+ New event" → rail (tap a passed dot returns) → wizard → Youth event → submit → `This campaign pays money missions, so it can't take a youth event.` | `SponsorGates.youthRefusal` returns null |
| E5 `sponsor_admin_test` | `sponsor admin` | `/admin/sponsors`: verify Skyline E2E, approve the quiz → both lists empty; `GET /brands/{slug}/campaigns/{id}` as white has no `QUIZ_NOT_REVIEWED` | the page does not invalidate its lists after an action |
| E6 `sponsor_packages_test` | `sponsor packages` | Signed out: `/sponsors` → Series "Start now" → sign-in → back on `/brand?package=series` → register "Aurora E2E" → campaign dialog with the Series chip and the ◎2,500 check → campaign page "Series Partner · 30 days" | `from` built from `matchedLocation` again |

Seed outputs are in the contract (`E2E_SPONSOR_*`, all passed as `--dart-define`).

## Migrations order

V140 (`V140__withdrawal_cancel_and_kyc_retake.sql`) is the latest today. **V141** `tournaments.youth` (B5) →
**V142** `sponsor_campaigns.package_id, ends_at` (B6) → **V143** `sponsor_consents_purpose_check` (B9). Each is a
guarded `DO $$ … to_regclass(...)` block with `ADD COLUMN IF NOT EXISTS`. A number is never taken in advance: `ls
src/main/resources/db/migration` before each commit, since a parallel session may have used it. Deploy: back on
every replica before the front; a rollback below V143 cannot read the new consent purposes.

## Testing and delivery

TDD per slice: a `test(...)` commit, then `feat(...)`/`fix(...)`. Back: full `./gradlew test`, plus
`WebSocketMessageAuthorizationTest`, `FreshDatabaseMigrationTest`, ArchUnit/Modulith (`compileTestKotlin --rerun`
after interface changes, since `SponsorPort` changes). Front: `rtk test -- flutter test`, `rtk err -- flutter
analyze`, `dart format --set-exit-if-changed`. E2E: `tool/e2e_web.sh --all` (12 old files + E2–E6, E1 extended),
each new file red on its mutation. Live check with flutter-skill on the web build: a mission push without reload;
launch and brand pages at three widths.

## Out of scope

KYB and a trust score; numbered invoices; a subscription; the planned placements (board watermark, "Presented by",
winner badge placement, brand puzzle) and templates (champion prediction, share card); RAFFLE and BADGE rewards;
age verification (Youth is the organizer's flag; it changes sponsorship only, not fees, prize models or
eligibility); a free-text sponsor name on a youth event (no brand to check); unrated tournament creation (so
CASUAL stays unreachable); per-campaign media consents; brand e-mail export for NEWSLETTER; breadcrumbs.

## Corrections

Design points the code made impossible or wrong, with the fix taken above:

- **Boost-0 settlement would fail on a CHECK.** `ck_sponsor_campaign_events_settled` (V89) refuses
  `paid + refunded > boost`; the listener writes the event's paid amounts onto the attached row. Fixed in S6: book
  campaign money only when `boost > 0`.
- **Zero-amount events never settle in the sponsor's view** (no receipt below `sponsorAmount > 0`), which with money
  off (production today) is every brand event. Fixed in S6: settled = receipt or terminal zero-amount tournament.
- **Series term.** `completeIfSettled` would close a 30-day campaign on its first settled event and never close an
  empty one after `ends_at`. Fixed in S7: wait for `ends_at`, complete empty campaigns, hourly sweep.
- **E2 cannot count two puzzles.** SOLVE_PUZZLE counts once a day and PUZZLE_STREAK counts days; no template
  moves on a second puzzle the same day. E2 uses one solve and two missions. The puzzle is pinned through the
  rating band because `/puzzles/free` serves at random.
- **The event payout line counts event-scoped missions only** (`SponsorMissionClaimRepository.kt:38-52`), so a
  puzzle payout never shows there; E2 seeds an event-scoped PAID claim. `players` is a lifetime headcount, so the
  copy is "◎N paid today · ◎T to M players in total", not "paid to M players today".
- **`ends_at` is TIMESTAMP**, not timestamptz, like its siblings and the `Date` mapping (schema validation).
- **Statement kinds follow ledger rows.** Launch holds fee and mission budget in one row (`CAMPAIGN_RESERVED`, not
  `FEE_RESERVED`); refunds are releases (no `*_REFUNDED`/`FEE_RELEASED` type exists); a mission payout carries no
  mission id. Added `mixed` for events where the payer also staked their own money.
- **Media consents are per brand** (existing unique key), not per campaign as board 2 draws it; withdrawal reuses
  `DELETE /missions/consents/{id}`; the brand list gains `nickname`.
- **Nothing tells a brand of a withdrawal**, so the consent sentences (NEWSLETTER included) no longer promise it:
  they say the person drops off the brand's list at once (S5 Texts), both text versions are `2026-10-17`, and stored
  rows keep the sentence they were granted on.
- **No FUND after `pay`** (fund unchanged); `ended` added to the push for `close`.
- **`owner` needs money on** (the launch reserve exists only with both enforce flags); `E2E_TOURNAMENT_PAID` dropped
  (no sponsor path reads `tournament.paid-enabled`).
- **The router drops the query** through `/signin?from=` (`matchedLocation`); fixed in S7.
- **Series sold a planned feature** ("Branded Puzzle of the Day"); replaced before it goes self-serve.
- **Package fixed at create** (update replaces all fields).
- **Attach races are serialized on the brand row**, not on the unique key (a caught violation fails the commit).
- Small additions the plan did not list: `User.isAdmin` on the front, `SponsorMissionDto.quizStatus`,
  `SponsorQuizDto.brandSlug/brandName`, `SponsorCampaignDto.takesEvents`, `blockedReason CAMPAIGN_CLOSED`,
  `SPONSOR_EVENT_HAS_MISSIONS`, `BOOSTS_NOT_COVERED`; the launch field's balance check applies only to the billing
  member's own balance; CASUAL is unreachable (no `rated` on create, `Tournament.rated` always true).
