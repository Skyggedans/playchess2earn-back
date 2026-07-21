-- Wire referral rewards into the real balance ledger now that a wallet exists.
--
-- referrals gains credited_at (stamped when the reward is paid into the wallet,
-- so a reward is credited at most once) and friend_bonus_amount (the invitee's
-- welcome boost, frozen at activation like reward_amount is for the referrer).
--
-- balance_transactions.type gains REFERRAL_BONUS. Hibernate does not widen the
-- CHECK for a new enum value (V21/V29 pattern), so recreate it with the full set.
-- Idempotent; also created by Hibernate (ddl-auto=update).

ALTER TABLE referrals ADD COLUMN IF NOT EXISTS credited_at TIMESTAMP;
ALTER TABLE referrals ADD COLUMN IF NOT EXISTS friend_bonus_amount NUMERIC(19, 2);

ALTER TABLE balance_transactions DROP CONSTRAINT IF EXISTS balance_transactions_type_check;

ALTER TABLE balance_transactions ADD CONSTRAINT balance_transactions_type_check
    CHECK (type IN (
        'CRYPTO_DEPOSIT',
        'CRYPTO_WITHDRAWAL',
        'FIAT_DEPOSIT',
        'FIAT_WITHDRAWAL',
        'GAME_RESERVE',
        'GAME_RESERVE_RELEASE',
        'GAME_WIN',
        'GAME_LOSS',
        'COMMISSION',
        'REFERRAL_BONUS',
        'ADJUSTMENT'
    ));
