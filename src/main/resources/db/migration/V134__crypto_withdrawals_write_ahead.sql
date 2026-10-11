-- EG-514: an ETH withdrawal records its transaction before it leaves.
--
-- The row used to be saved only after eth_sendRawTransaction answered. A
-- timeout, or a replica stopping in between, left it APPROVED, and the next
-- tick sent it again with a new nonce: if the first transaction had got out,
-- the user was paid twice. The sender now writes the nonce, the hash and the
-- signed bytes (raw_tx) as PROCESSING first, and broadcasts after. A send
-- whose answer never came stays PROCESSING, and the poll re-sends those same
-- bytes while the node does not know the hash: the same transaction, never a
-- second one.
--
-- resend_count: how many times the row went back for a new nonce because
-- another transaction had taken its own -- the one case where its transaction
-- can provably never be mined. After crypto.withdrawal.max-resends it goes
-- back to an admin instead.
--
-- nonce has existed since V37 and was never written.

ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS raw_tx TEXT;
ALTER TABLE crypto_withdrawals ADD COLUMN IF NOT EXISTS resend_count INTEGER NOT NULL DEFAULT 0;
