# Технический справочник — implementation-level

Точные алгоритмы, форматы данных, API библиотек, JSON-RPC методы, параметры протоколов. Документ предназначен для разработчиков, которые пишут код этого модуля.

Концептуальные объяснения (зачем нужен sweep, что такое hot wallet и т.д.) опущены — это раскрыто в [CRYPTO_MODULE.md](CRYPTO_MODULE.md).

---

## I. Криптографические примитивы

### 1.1 Эллиптическая кривая secp256k1

**Уравнение**: `y² = x³ + 7 (mod p)` над полем `F_p`, где `p = 2^256 − 2^32 − 977` (256-битное простое).

**Параметры**:
```
p (характеристика поля)  = 0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F
n (порядок группы)        = 0xFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141
G (генератор), x          = 0x79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798
G, y                      = 0x483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8
cofactor (h)              = 1
```

**Размер приватного ключа**: 32 байта (256 бит), число в диапазоне `[1, n−1]`.
**Размер публичного ключа (несжатый)**: 64 байта = `X (32) || Y (32)`.
**Сжатый формат**: 33 байта = `0x02 (Y чётный) или 0x03 (Y нечётный) || X (32)`.

**Операция деривации публичного ключа из приватного**:
```
publicKey = privateKey × G    (скалярное умножение точки на эллиптической кривой)
```

Эту же кривую используют Bitcoin, Ethereum, Tron, BSC, Polygon — всё, что мы поддерживаем.

### 1.2 ECDSA подпись

**Алгоритм signing(message, privateKey)** на secp256k1:

```
1. k ← криптографически случайный nonce из [1, n−1]
   (или детерминированный по RFC 6979 — рекомендуется!)
2. R = k × G (точка на кривой)
3. r = R.x mod n      → если r == 0, повторить с новым k
4. s = k^(-1) × (z + r × privateKey) mod n
   где z = первые 256 бит keccak256(message), интерпретированные как число
   → если s == 0, повторить
5. recoveryId = 0 или 1 (вычисляется чтобы можно было восстановить публичный ключ)
6. Возвращаем (r, s, recoveryId)
```

**Размер подписи**: 65 байт = `r (32) || s (32) || v (1)`, где `v` — recoveryId (закодированный).

**Malleability fix**: если `s > n/2`, заменяем `s := n − s` (BIP-62). Без этого одну и ту же tx можно дважды записать.

### 1.3 EIP-155 (Ethereum replay protection)

Старый формат: `v = recoveryId + 27` (так в Bitcoin).
EIP-155: `v = recoveryId + chainId × 2 + 35`.

Для mainnet (`chainId=1`):
- `v = 37` если `recoveryId = 0`
- `v = 38` если `recoveryId = 1`

Для Polygon (`chainId=137`):
- `v = 309` или `310`.

Это защищает: подписанную для Ethereum транзакцию **нельзя** воспроизвести на Polygon.

В EIP-1559 транзакциях `v` — это просто 0/1 (упрощено).

### 1.4 keccak256 vs SHA3-256

**keccak256** — это **NIST-pre-standardization-версия** SHA-3. Стандартный SHA-3 финализирован с другим padding (0x06 вместо 0x01). Ethereum использует именно **keccak256**, а не финализированный SHA-3.

Это **частая ошибка** — взять стандартную SHA-3 библиотеку и получить неправильные хеши.

В web3j:
```java
byte[] hash = org.web3j.crypto.Hash.sha3(data);  // <-- это keccak256, не SHA-3!
```

Свойства: 256-битный выход, коллизионная стойкость 2^128.

Используется для:
- Адреса Ethereum (`keccak256(pubkey)[12:]`)
- ID функции в ABI (`keccak256("transfer(address,uint256)")[:4]`)
- Хеш транзакции
- Топик события (`keccak256("Transfer(address,address,uint256)")`)

### 1.5 PBKDF2-HMAC-SHA512

Используется в BIP-39 для генерации seed из мнемоники.

```
PBKDF2(
    password = NFKD(mnemonic_phrase),    // Unicode-нормализованная фраза
    salt = "mnemonic" + NFKD(passphrase), // префикс "mnemonic" обязателен
    iterations = 2048,
    hash = HMAC-SHA512,
    outputLength = 64 bytes
) → seed (64 байта)
```

2048 итераций — намеренно медленно (~10 мс на CPU), чтобы атака brute-force была дорогой.

В web3j: `MnemonicUtils.generateSeed(mnemonic, passphrase)`.

---

## II. HD-Wallet — точные алгоритмы

### 2.1 BIP-39: mnemonic → seed

**Encoding (генерация мнемоники)**:
```
1. entropy ← 128/160/192/224/256 случайных бит (мы используем 256)
2. checksum = первые (entropy_bits / 32) бит SHA256(entropy)
   Для 256 бит → 8 бит чексумы
3. mnemonic_bits = entropy || checksum  (264 бита для 24 слов)
4. Разбиваем mnemonic_bits на группы по 11 бит → 24 числа в [0, 2047]
5. Каждое число = индекс в стандартном wordlist (английский — 2048 слов)
```

**Decoding (мнемоника → seed)** — то, что делаем мы:
```
seed = PBKDF2(mnemonic_phrase, "mnemonic" + passphrase, 2048, HMAC-SHA512, 64)
```

Заметь: при декодинге мы **не проверяем** энтропию обратно. Любая фраза из 24 правильных слов даст какой-то seed (просто не пройдёт validation на чексуму).

### 2.2 BIP-32 master key generation

Из 64-байтного seed → master HD key:
```
I = HMAC-SHA512(key="Bitcoin seed", message=seed)
master_private_key = I[0:32]      // первые 32 байта
master_chain_code  = I[32:64]     // последние 32 байта

Проверка: master_private_key должен быть в [1, n−1].
Если нет (вероятность ~2^-128, практически 0) — берём новый seed.
```

В web3j: `Bip32ECKeyPair.generateKeyPair(seed)`.

**HD-ключ** = пара (private_key, chain_code). Chain_code добавляет 256 бит дополнительной энтропии при деривации детей — без него можно было бы восстановить мастер из любого ребёнка.

### 2.3 BIP-32 CKDpriv (child key derivation, приватный)

Дано: parent `(k_par, c_par)` и индекс ребёнка `i`.
Получить: child `(k_i, c_i)`.

```
If i >= 2^31 (hardened child):
    data = 0x00 || serialize256(k_par) || serialize32(i)
Else (non-hardened child):
    data = serialize_compressed_pubkey(k_par × G) || serialize32(i)

I = HMAC-SHA512(key = c_par, message = data)
I_L = I[0:32]
I_R = I[32:64]

k_i = (I_L + k_par) mod n
c_i = I_R

Проверка: I_L < n и k_i != 0. Если нет — перейти к индексу i+1.
```

### 2.4 BIP-32 CKDpub (child public key derivation, non-hardened only)

Для **non-hardened** детей можно вывести child public key из parent public key (без знания приватки):

```
data = serialize_compressed_pubkey(K_par) || serialize32(i)
I = HMAC-SHA512(key = c_par, message = data)
K_i = (I_L × G) + K_par     // сложение точек на кривой
c_i = I_R
```

Это полезно для **watch-only** кошельков (выдать публичный ключ серверу, который генерирует адреса, но не имеет приватного).

В нашем случае пока не используется — мы всегда деривируем из приватной части.

### 2.5 BIP-44 path semantics

Стандарт **m / purpose' / coin_type' / account' / change / address_index**:

| Уровень | Hardened? | Значение в нашем коде |
|---|---|---|
| `purpose` | да | `44'` (всегда для BIP44) |
| `coin_type` | да | `60'` (ETH) / `195'` (TRX) |
| `account` | да | `0'` (мы используем один account) |
| `change` | нет | `0` (external chain — приёмные адреса) |
| `address_index` | нет | `user.id` |

**Полный path для user_42 на Ethereum**:
```
m / 44' / 60' / 0' / 0 / 42
```

В виде массива int (как требует web3j):
```kotlin
val HARDENED = 0x80000000.toInt()
val path = intArrayOf(
    44 or HARDENED,
    60 or HARDENED,
    0 or HARDENED,
    0,
    42
)
```

`Bip32ECKeyPair.HARDENED_BIT` в web3j — это `0x80000000`.

---

## III. Ethereum protocol

### 3.1 Адрес: расчёт + EIP-55 checksum

```
publicKey = privateKey × G       (64 байта: X || Y)
hash = keccak256(publicKey)      (32 байта)
address_bytes = hash[12:32]      (последние 20 байт)
address_hex = "0x" + lowercase_hex(address_bytes)  (42 символа)
```

**EIP-55 checksum** делает заглавными буквы a-f по правилу: если соответствующий nibble keccak256(lowercase_address)[i] >= 8 → uppercase.

```python
def to_checksum(addr_lower):  # без 0x
    hash = keccak256(addr_lower.encode("ascii"))
    out = ""
    for i, c in enumerate(addr_lower):
        if c.isalpha() and hash[i // 2] & (0x80 if i % 2 == 0 else 0x08):
            out += c.upper()
        else:
            out += c
    return "0x" + out
```

В web3j: `Keys.toChecksumAddress(addressLowercase)`.

Адрес без чексумы и с чексумой — **технически** один и тот же адрес. Чексум-форма защищает от опечаток (как номер банковской карты).

### 3.2 RLP encoding (Recursive Length Prefix)

Формат сериализации Ethereum. Любые данные кодируются как **строки** (последовательности байт) и **списки** (массивы любых RLP-объектов).

**Правила кодирования строки** (длина L байт):
```
L == 1 и байт < 0x80:  один байт, как есть
L <= 55:               0x80 + L || байты
L > 55:                0xB7 + bytes_in_length || length || байты
```

**Правила кодирования списка** (общая длина содержимого после RLP P байт):
```
P <= 55:               0xC0 + P || rlp_concatenation
P > 55:                0xF7 + bytes_in_length || length || rlp_concatenation
```

**Пример: RLP("dog")**:
```
"dog" = байты [0x64, 0x6f, 0x67] длина 3
→ 0x83 (0x80+3) + "dog" = [0x83, 0x64, 0x6f, 0x67]
```

**Пример: RLP([])**:
```
пустой список → [0xC0]
```

**Пример: RLP(["cat", "dog"])**:
```
содержимое = RLP("cat") || RLP("dog") = [0x83, "cat", 0x83, "dog"] = 8 байт
→ 0xC8 || содержимое
```

**Целые числа** кодируются как big-endian байты с обрезанными ведущими нулями. Число 0 кодируется как пустая строка `[0x80]`.

Используется в Ethereum для сериализации **всего**: транзакций, блоков, состояния. В web3j всё это скрыто в `TransactionEncoder`.

### 3.3 Транзакция Legacy (тип 0)

Поля транзакции **до подписи**:
```
[
    nonce,         // big-endian uint
    gasPrice,      // wei per gas unit
    gasLimit,      // макс. газа на эту tx
    to,            // 20-byte address или 0x для деплоя
    value,         // wei to transfer
    data,          // calldata (bytes)
    chainId,       // EIP-155
    0, 0           // empty r, s (для подписи)
]
```

Эти 9 полей RLP-кодируются → байты `tx_for_signing`.

**Что подписывается**: `keccak256(tx_for_signing)` → ECDSA-подпись → получаем `(r, s, v)`.

**Финальная транзакция** RLP с подписанными полями:
```
[nonce, gasPrice, gasLimit, to, value, data, v, r, s]
```

Это посылается в `eth_sendRawTransaction`.

### 3.4 Транзакция EIP-1559 (тип 2)

Новый формат с 2021 года (London hardfork). Заменил `gasPrice` на два поля.

Структура:
```
0x02 ||  // type-byte (отличается от Legacy)
RLP([
    chainId,
    nonce,
    maxPriorityFeePerGas,  // "чаевые" майнеру за приоритет
    maxFeePerGas,          // абсолютный максимум, что я плачу за газ
    gasLimit,
    to,
    value,
    data,
    accessList,            // EIP-2930, обычно пустой массив
    v, r, s
])
```

**Реальная цена газа**:
```
actualGasPrice = min(maxFeePerGas, baseFeePerGas + maxPriorityFeePerGas)
where baseFeePerGas — динамический параметр сети
```

`baseFeePerGas` каждого блока поднимается/опускается на 12.5% в зависимости от загруженности. **Сжигается** (burned) — никто не получает.

`maxPriorityFeePerGas` — что-то вроде "чаевых" майнеру за то что он включит твою tx раньше.

Преимущество: предсказуемость цен, отсутствие проблем "поставил мало газа — tx навсегда зависла".

В web3j: `RawTransaction.createTransaction(chainId, nonce, gasLimit, to, value, data, maxPriorityFeePerGas, maxFeePerGas)`.

### 3.5 Подпись транзакции (в коде)

```kotlin
import org.web3j.crypto.RawTransaction
import org.web3j.crypto.TransactionEncoder
import org.web3j.crypto.Credentials

val credentials: Credentials = Credentials.create(privateKeyHex)
val rawTx = RawTransaction.createTransaction(
    chainId = 1L,
    nonce = BigInteger.valueOf(nonce),
    gasLimit = BigInteger.valueOf(65000),
    to = "0xRecipient...",
    value = BigInteger.ZERO,
    data = abiEncodedFunctionCall,
    maxPriorityFeePerGas = BigInteger.valueOf(2_000_000_000L), // 2 gwei
    maxFeePerGas = BigInteger.valueOf(30_000_000_000L)         // 30 gwei
)
val signedTxBytes: ByteArray = TransactionEncoder.signMessage(rawTx, chainId, credentials)
val signedTxHex: String = Numeric.toHexString(signedTxBytes)

// Послать в блокчейн:
val response = web3j.ethSendRawTransaction(signedTxHex).send()
val txHash = response.transactionHash
```

### 3.6 ABI encoding функций

**Function selector** — первые 4 байта keccak256 от сигнатуры:
```
keccak256("transfer(address,uint256)") =
  0xa9059cbb2ab09eb219583f4a59a5d0623ade346d962bcd4e46b11da047c9049b
Selector: 0xa9059cbb (первые 4 байта)
```

**Известные селекторы ERC-20**:
| Функция | Сигнатура | Selector |
|---|---|---|
| `balanceOf` | `balanceOf(address)` | `0x70a08231` |
| `transfer` | `transfer(address,uint256)` | `0xa9059cbb` |
| `approve` | `approve(address,uint256)` | `0x095ea7b3` |
| `transferFrom` | `transferFrom(address,address,uint256)` | `0x23b872dd` |
| `decimals` | `decimals()` | `0x313ce567` |

### 3.7 ABI encoding типов

Аргументы кодируются после selector. Все базовые типы — **по 32 байта** с padding (big-endian).

**Простые типы**:
- `uint256` — число big-endian, padded слева нулями до 32 байт.
- `address` (20 байт) — padded слева нулями до 32 байт.
- `bool` — 0x...01 или 0x...00, 32 байта.
- `bytes32` — как есть, padded справа.

**Динамические типы** (`bytes`, `string`, `T[]`):
- В позиции аргумента — `offset` (uint256), указывающий куда смотреть в data.
- По offset: сначала `length` (uint256), потом сами данные (padded справа до 32 байт).

**Пример полного calldata для `transfer(0x123..., 1000000)`**:
```
0xa9059cbb                                                           // selector
000000000000000000000000123abc...                                   // address padded (32 байт)
00000000000000000000000000000000000000000000000000000000000F4240    // 1000000 в hex (32 байт)
```

Итого: 4 + 32 + 32 = 68 байт calldata.

В web3j:
```kotlin
import org.web3j.abi.FunctionEncoder
import org.web3j.abi.datatypes.Function
import org.web3j.abi.datatypes.Address
import org.web3j.abi.datatypes.generated.Uint256

val function = Function(
    "transfer",
    listOf(
        Address("0x123..."),
        Uint256(BigInteger.valueOf(1000000))
    ),
    emptyList<TypeReference<*>>()  // return types — пусто для encode
)
val encoded: String = FunctionEncoder.encode(function)  // "0xa9059cbb000...0F4240"
```

### 3.8 Event logs формат

Событие на блокчейне:
```
event Transfer(address indexed from, address indexed to, uint256 value)
```

Сохраняется в **receipt** транзакции как лог. Поля лога:
```
{
    address:           // адрес контракта, эмитнувшего событие
    topics: [String],  // до 4 топиков, каждый 32 байта
    data:              // не-indexed аргументы, ABI-encoded
    blockNumber, transactionHash, logIndex
}
```

**Правила topics**:
- `topics[0]` = keccak256 от сигнатуры события: `keccak256("Transfer(address,address,uint256)")`.
- `topics[1..3]` = по одному на **indexed** аргумент. Адрес padded слева до 32 байт.
- Не-indexed аргументы упаковываются в `data`.

**Известные сигнатуры**:
| Event | Topic[0] |
|---|---|
| `Transfer(address,address,uint256)` | `0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef` |
| `Approval(address,address,uint256)` | `0x8c5be1e5ebec7d5bd14f71427d1e84f3dd0314c0f7b2291e5b200ac8c7c3b925` |

**Парсинг Transfer**:
```kotlin
val topic1 = log.topics[1]   // from, 32 байта hex
val topic2 = log.topics[2]   // to, 32 байта hex
val fromAddress = "0x" + topic1.substring(topic1.length - 40)  // последние 40 hex = 20 байт
val toAddress = "0x" + topic2.substring(topic2.length - 40)
val value = Numeric.decodeQuantity(log.data)  // uint256 → BigInteger
```

### 3.9 JSON-RPC: используемые методы

Это методы, которые мы вызываем через `web3j`:

#### `eth_blockNumber`
```http
POST /
Content-Type: application/json

{"jsonrpc":"2.0","method":"eth_blockNumber","params":[],"id":1}

Response: {"jsonrpc":"2.0","result":"0x10D4F3E","id":1}
```
Возвращает: текущая высота блокчейна (hex).

#### `eth_getLogs`
```json
{
  "jsonrpc":"2.0",
  "method":"eth_getLogs",
  "params":[{
    "fromBlock": "0x10D4F00",
    "toBlock": "0x10D4F3E",
    "address": "0xdAC17F958D2ee523a2206206994597C13D831ec7",
    "topics": [
      "0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef"
    ]
  }],
  "id":1
}
```
Возвращает список логов в указанном блок-диапазоне для контракта.

**Лимиты провайдеров**:
- Alchemy free: 500 блоков max, 1000 логов max.
- Alchemy paid: 2000 блоков, 10000 логов.
- Infura: 10000 логов в ответе.

#### `eth_sendRawTransaction`
```json
{
  "jsonrpc":"2.0",
  "method":"eth_sendRawTransaction",
  "params":["0x02f870010..."],  // signed RLP-encoded tx
  "id":1
}

Response: {"jsonrpc":"2.0","result":"0xab12...txHash","id":1}
```

#### `eth_getTransactionReceipt`
Проверка статуса tx. Возвращает receipt:
```json
{
  "blockNumber": "0x...",
  "status": "0x1",       // 0x1 = success, 0x0 = failed
  "gasUsed": "0x...",
  "logs": [...]
}
```

#### `eth_getTransactionCount`
```json
{
  "method":"eth_getTransactionCount",
  "params":["0xMyAddress...", "latest"]  // или "pending"
}
```
Возвращает **nonce** — следующий ожидаемый sequence number для этого адреса.
- `"latest"` — nonce подтверждённых tx
- `"pending"` — включая tx в mempool (рекомендуется при подписи новой tx)

#### `eth_estimateGas`
```json
{
  "method":"eth_estimateGas",
  "params":[{"from":"0x...", "to":"0x...", "data":"0x..."}]
}
```
Возвращает оценку газа. Это **симуляция** — реальное значение может отличаться. Обычно умножают на 1.2 для safety margin.

#### `eth_feeHistory` (для EIP-1559)
Используется для оценки `maxPriorityFeePerGas`:
```json
{
  "method":"eth_feeHistory",
  "params":[5, "latest", [25, 50, 75]]
}
```
Возвращает baseFee и percentile-распределение чаевых за последние блоки.

#### `eth_gasPrice` (Legacy)
Возвращает рекомендуемую gasPrice. Использовать только если шлёшь Legacy tx.

### 3.10 Gas механика

**Constants**:
```
21,000   — базовая стоимость любой tx
68       — за каждый non-zero байт calldata
16       — за каждый zero байт calldata (после EIP-2028)
20,000   — за SSTORE на нулевой слот (запись в storage впервые)
5,000    — за SSTORE на ненулевой слот
2,300    — лимит газа на forwarded call (стандартный)
```

**Транзакция transfer USDT** (детальный расход):
```
21,000  — базовая
+1,000  — calldata (4+32+32 = 68 байт; 4 ненулевых селектор, остальное mix)
+~3,000 — внешний call CALL
+~5,000 — SLOAD/SSTORE balances[from], balances[to]
+~10,000— logging Transfer event
+~5,000 — другие операции

Итого: ~45,000-65,000 газа. USDT-контракт специально консервативен в SSTORE.
```

### 3.11 Nonce и его жизнь

**Nonce** — счётчик транзакций конкретного адреса. У каждого `from` — свой счётчик, начиная с 0. Каждая успешная tx увеличивает на 1.

**Правила**:
- tx с nonce=N выполнится **только если** все tx с меньшими nonce уже выполнены.
- tx с nonce=N можно **заменить**, если послать новую tx с тем же nonce, но gasPrice ≥ 110% от старой.
- **Gap** (отправил nonce=5 не отправив 4) → tx 5 застрянет в mempool пока не появится 4.

**Production-проблема**: при параллельных запросах надо **синхронно выдавать nonce**. Если 2 потока одновременно подпишут tx с nonce=N — одна провалится.

Решение: nonce-manager (синхронизированный счётчик в памяти, инкрементируется при подписи, в БД для durability).

```kotlin
class NonceManager(private val web3j: Web3j) {
    private val nextNonce = ConcurrentHashMap<String, AtomicLong>()
    
    @Synchronized
    fun acquire(address: String): BigInteger {
        val counter = nextNonce.computeIfAbsent(address) {
            val onChain = web3j.ethGetTransactionCount(it, "pending").send()
                .transactionCount.toLong()
            AtomicLong(onChain)
        }
        return BigInteger.valueOf(counter.getAndIncrement())
    }
}
```

---

## IV. Tron protocol

### 4.1 Адрес Tron

```
1. publicKey = privateKey × G        (та же secp256k1)
2. raw20 = keccak256(publicKey)[12:] (та же формула что Ethereum!)
3. payload = 0x41 || raw20           (21 байт)
4. checksum = sha256(sha256(payload))[:4]
5. address_bytes = payload || checksum    (25 байт)
6. address_string = Base58(address_bytes) (34 символа, начинается с 'T')
```

**Префикс байт 0x41** определяет mainnet. Testnet (Nile) использует 0xa0.

В TVM-вызовах адрес часто передаётся как `0x41 || raw20` (42 hex символа) — **без** Base58 кодирования. Это hex-формат адреса в TronGrid API ответах.

### 4.2 Транзакция Tron (Protocol Buffers)

Tron не использует RLP, а **Protocol Buffers**. Структура:

```protobuf
message Transaction {
    message raw {
        bytes ref_block_bytes = 1;       // ссылка на предыдущий блок (anti-replay)
        bytes ref_block_hash = 2;
        int64 expiration = 8;            // unix timestamp, после tx отбрасывается
        repeated Contract contract = 11; // обычно один контракт
        int64 timestamp = 14;
        int64 fee_limit = 18;            // макс. TRX/sun, что я плачу
    }
    raw raw_data = 1;
    repeated bytes signature = 2;        // ECDSA подпись (65 байт)
}

message Contract {
    ContractType type = 1;
    google.protobuf.Any parameter = 2;
}

enum ContractType {
    TransferContract = 1;            // TRX → TRX
    TriggerSmartContract = 31;       // вызов TRC-20
    FreezeBalanceV2Contract = 54;    // staking v2
    DelegateResourceContract = 57;   // делегирование energy/bandwidth
    // ... много других
}
```

**Подпись**:
```
txId = sha256(raw_data_serialized)
signature = ECDSA_sign(txId, privateKey)  // r || s || recoveryId, 65 байт
```

Заметь: `sha256`, а не `keccak256` как в Ethereum! Это критично — частая ошибка.

### 4.3 TVM vs EVM

**TVM** (Tron Virtual Machine) — почти полная копия EVM с отличиями:
- Большинство опкодов Ethereum работают.
- Адреса 21 байт vs 20 (с префиксом 0x41).
- Газ заменён на **energy** (см. ниже).
- Некоторые опкоды отсутствуют или ведут себя иначе.

Solidity-контракты можно написать на стандартном Solidity (Tron-flavored с поддержкой TVM extensions) и развернуть на Tron. **TRC-20 = тот же ERC-20 на TVM.**

### 4.4 Bandwidth — модель ресурсов

**Bandwidth** — на оплату byte-size транзакции.

```
Каждый адрес имеет:
  freeNetUsage    — использовано сегодня бесплатно
  freeNetLimit    — 600 в день (с регенерацией)
  netUsage        — использовано из staked
  netLimit        — total bandwidth из staked TRX
```

Простой TRX transfer ≈ 270 bandwidth. 600 freeNetLimit хватает на ~2 transfer в сутки.

Если bandwidth не хватает — **сжигается TRX** из баланса. Цена сжигания: `1 byte ≈ 1000 sun = 0.001 TRX`.

Регенерация бесплатного: 600 в сутки (выдаётся постепенно, не одной "пачкой").

### 4.5 Energy — модель ресурсов

**Energy** — на оплату вычислений в TVM (только для смарт-контрактов).

```
Каждый адрес имеет:
  energyUsage         — использовано
  energyLimit         — из staked TRX
```

Energy **не выдаётся бесплатно**. Без staking приходится сжигать TRX:
```
1 energy ≈ 280 sun (динамическая ставка)
USDT transfer ≈ 32000 energy ≈ 9 TRX ≈ $1.30
```

### 4.6 Stake 2.0 — FreezeBalanceV2

**Стейкинг** = заморозка TRX → получение energy или bandwidth.

```protobuf
message FreezeBalanceV2Contract {
    bytes owner_address = 1;
    int64 frozen_balance = 2;        // сколько TRX заморозить (в sun)
    ResourceCode resource = 3;       // BANDWIDTH или ENERGY
}
```

Заморозка не лимитирована по времени. Чтобы разморозить — `UnfreezeBalanceV2Contract`, после которой TRX **застрял на 14 дней** перед возвратом.

**Соотношение energy / staked TRX**:
```
energy_per_TRX = global_energy_supply / total_staked_for_energy
≈ 8-12 energy на 1 staked TRX (динамически)
```

То есть 1000 staked TRX ≈ 10,000 energy = 1 USDT transfer в день (один!).
Для реального бизнеса часто нужно 100,000+ TRX в staking.

### 4.7 Делегирование ресурсов

Энергию из стейкинга можно **передавать** другим адресам:

```protobuf
message DelegateResourceContract {
    bytes owner_address = 1;       // адрес-стейкер
    int64 balance = 2;             // сколько передаём (в sun-эквиваленте)
    ResourceCode resource = 3;     // BANDWIDTH или ENERGY
    bytes receiver_address = 4;    // кому передаём
    bool lock = 5;                 // блокировка возврата
    int64 lock_period = 6;         // период блокировки (если lock=true)
}
```

**Сценарий для бизнеса**:
```
hot_wallet застейкан 100,000 TRX → имеет ~1,000,000 energy в день
User_42 имеет 100 USDT, нужно sweep
   ↓
hot_wallet делегирует 50,000 energy на user_42 address
   ↓
user_42 подписывает TRC-20 transfer на hot_wallet — использует delegated energy
   ↓
после tx hot_wallet может отозвать energy обратно:
   UnDelegateResourceContract на user_42
```

**Эффект**: транзакция user_42 не требует TRX на user_42 (используется energy от hot_wallet) → почти бесплатный sweep.

### 4.8 TronGrid REST API

Базовый URL: `https://api.trongrid.io` (mainnet) или `https://api.shasta.trongrid.io` (testnet Shasta).

**Аутентификация**: header `TRON-PRO-API-KEY: <key>`. Без него лимит ~15 RPS.

#### `GET /v1/contracts/{contract}/events`
Получение Transfer-событий (мы используем для мониторинга депозитов).

Параметры:
- `event_name` — например "Transfer"
- `min_block_timestamp` — миллисекунды unix
- `max_block_timestamp` — опционально
- `limit` — до 200 на страницу
- `order_by` — `block_timestamp,asc` или `block_timestamp,desc`
- `fingerprint` — для пагинации

Ответ:
```json
{
  "data": [
    {
      "transaction_id": "abc...",
      "block_number": 12345,
      "block_timestamp": 1234567890000,
      "contract_address": "TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t",
      "event_name": "Transfer",
      "result": {
        "from": "41abc...",       // hex с префиксом 41 (42 chars)
        "to": "41def...",
        "value": "1000000",       // в minimal units токена
        "0": "41abc...",          // дублирует named keys позиционно
        "1": "41def...",
        "2": "1000000"
      },
      "event_index": 0
    }
  ],
  "success": true,
  "meta": {
    "fingerprint": "...",
    "links": { "next": "https://api.trongrid.io/v1/...?fingerprint=..." }
  }
}
```

#### `POST /wallet/getnowblock`
Текущий блок. Тело — пустой JSON `{}`.

Ответ:
```json
{
  "blockID": "...",
  "block_header": {
    "raw_data": {
      "number": 12345,
      "timestamp": 1234567890000
    }
  }
}
```

#### `POST /wallet/triggerconstantcontract`
Симуляция вызова контракта (как `eth_call`). Не отправляет tx, только смотрит результат.

#### `POST /wallet/triggersmartcontract`
Создаёт **неподписанную** tx для вызова контракта. Возвращает raw tx, который надо подписать локально и потом отправить через `/wallet/broadcasttransaction`.

```json
Request:
{
  "owner_address": "41...",         // hex
  "contract_address": "41TR7NHq...",
  "function_selector": "transfer(address,uint256)",
  "parameter": "000...000",         // ABI-encoded params (32+32 байт)
  "fee_limit": 100000000,            // макс. sun, 100 TRX
  "call_value": 0,
  "visible": false
}

Response:
{
  "transaction": {
    "raw_data": {...},
    "raw_data_hex": "..."
  },
  "result": {"result": true},
  ...
}
```

Дальше подпись локально и `POST /wallet/broadcasttransaction`:
```json
{
  "raw_data": {...},
  "raw_data_hex": "...",
  "signature": ["abc...hex 65 байт"]
}
```

#### `POST /wallet/getaccount`
Информация об адресе: баланс TRX, energy/bandwidth, frozen, и т.д.

#### `POST /wallet/freezebalancev2`
Создаёт неподписанную stake tx (FreezeBalanceV2). Дальше — подпись и broadcast.

#### `POST /wallet/delegateresource`
Создаёт неподписанную delegate tx. Аналогично.

### 4.9 TRC-20 transfer — детальный вызов

Чтобы перевести 100 USDT (decimals=6, value = 100_000_000 sun-эквивалент):

```kotlin
// 1. Соберём параметры ABI-encoded (без selector):
//    transfer(toAddress, amount) = address(32) + uint256(32) = 64 байта
val toHex = "41" + recipientHex.removePrefix("0x")  // 21-байт Tron addr
val toPadded = toHex.padStart(64, '0')              // 32 байта
val amountPadded = "0".repeat(50) + "5F5E100"        // 100_000_000 в hex
val parameter = toPadded + amountPadded

// 2. POST /wallet/triggersmartcontract
val request = """
{
  "owner_address": "$ownerHex",
  "contract_address": "$usdtContractHex",
  "function_selector": "transfer(address,uint256)",
  "parameter": "$parameter",
  "fee_limit": 100000000
}
""".trimIndent()

// 3. Получаем transaction.raw_data_hex
// 4. txID = sha256(raw_data_hex bytes)
// 5. signature = ECDSA-sign(txID, ourPrivateKey)
// 6. POST /wallet/broadcasttransaction с raw_data + signature
```

### 4.10 Активация адреса

Особенность Tron: **получение** TRX или TRC-20 на **новый** адрес впервые требует **активации** = плата 1 TRX от плательщика. Если у плательщика недостаточно bandwidth — будет потеряно 1 TRX дополнительно.

Это значит: когда наш monitor видит депозит на адрес, который ни разу не получал ничего, всё работает (отправитель уже заплатил). Но при первом исходящем (sweep) с этого адреса — он считается уже активным, проблем нет.

---

## V. Forwarder pattern + CREATE2

### 5.1 CREATE opcode (старый)

Деплой нового контракта из существующего:
```
address = keccak256(rlp_encode([sender_address, sender_nonce]))[12:]
```

Адрес зависит от **nonce** деплоера → недетерминистичен (зависит от истории).

### 5.2 CREATE2 opcode (новый, EIP-1014)

Адрес вычисляется заранее:
```
address = keccak256(0xff || deployer_address || salt || keccak256(init_code))[12:]

Параметры:
  deployer_address — 20 байт, адрес контракта который вызывает CREATE2
  salt             — 32 байта, выбирается деплоером (мы используем salt = userId)
  init_code        — bytecode конструктора + аргументы
```

Все компоненты известны **до** деплоя → адрес предсказуем.

### 5.3 Solidity Forwarder контракт (минимальный)

```solidity
// SPDX-License-Identifier: MIT
pragma solidity ^0.8.20;

interface IERC20 {
    function transfer(address to, uint256 amount) external returns (bool);
    function balanceOf(address) external view returns (uint256);
}

contract Forwarder {
    address public constant HOT_WALLET = 0x000000000000000000000000000000000000Cafe;

    // Кто угодно может вызвать — оптимизация газа.
    // Контракт ничего ценного у себя не имеет, кроме токенов которые надо вытолкнуть.
    function flush(address token) external {
        uint256 balance = IERC20(token).balanceOf(address(this));
        if (balance > 0) {
            IERC20(token).transfer(HOT_WALLET, balance);
        }
    }

    // Получение нативного ETH/TRX, если кто-то прислал
    receive() external payable {
        (bool ok,) = HOT_WALLET.call{value: msg.value}("");
        require(ok);
    }
}
```

### 5.4 Bytecode деплоя (init code)

При компиляции Solidity → 2 bytecode:
- **Init code** (~200-300 байт) — выполняется один раз при деплое, возвращает runtime code.
- **Runtime code** (~150-250 байт) — то, что остаётся на блокчейне.

Для Forwarder выше (после optimizer) init code примерно (зависит от компилятора):
```
608060405234801561001057600080fd5b50610... (всего ~600 байт)
```

В **CREATE2 формуле** мы используем `keccak256(init_code)` где init_code включает constructor аргументы. У нашего Forwarder нет аргументов конструктора → init_code = чистый compiled bytecode.

### 5.5 InitCodeHash — константа

Поскольку Forwarder одинаков для всех пользователей, его `init_code_hash` — **константа** для нашего проекта:

```kotlin
// В CryptoProperties или захардкодить:
const val FORWARDER_INIT_CODE_HASH = "0xabc123...32 байта"

fun computeForwarderAddress(userId: Long): String {
    val salt = padToBytes32(userId.toBigInteger())
    val data = byteArrayOf(0xff.toByte()) +
               hexToBytes(factoryAddress) +
               salt +
               hexToBytes(FORWARDER_INIT_CODE_HASH)
    val hash = Hash.sha3(data)  // keccak256
    return Keys.toChecksumAddress("0x" + hash.takeLast(20).toHex())
}
```

### 5.6 Batch deploy pattern (фабрика)

```solidity
contract ForwarderFactory {
    function batchDeployAndFlush(bytes32[] calldata salts, address token) external {
        for (uint i = 0; i < salts.length; i++) {
            bytes32 salt = salts[i];
            address forwarderAddr = computeAddress(salt);
            
            // Если контракта ещё нет — деплоим
            if (forwarderAddr.code.length == 0) {
                Forwarder forwarder = new Forwarder{salt: salt}();
                require(address(forwarder) == forwarderAddr);
            }
            
            // Вызываем flush
            Forwarder(forwarderAddr).flush(token);
        }
    }
    
    function computeAddress(bytes32 salt) public view returns (address) {
        bytes32 hash = keccak256(abi.encodePacked(
            bytes1(0xff),
            address(this),
            salt,
            keccak256(type(Forwarder).creationCode)
        ));
        return address(uint160(uint256(hash)));
    }
}
```

**Стоимость одного batchDeployAndFlush на 10 пользователей**:
- Базовая tx: 21,000 газа
- 10 × деплой Forwarder: ~400,000 газа (~$2 на 10 = $0.20 per user)
- 10 × IERC20.transfer: ~500,000 газа
- Итого ~920,000 газа = $5-15 за 10 пользователей = **$0.50-1.50 на пользователя**

vs прямой EOA-sweep: $5-10 на пользователя. **Экономия 5-10x.**

---

## VI. web3j API reference (что мы реально используем)

### 6.1 Web3j (entry point)

```kotlin
val web3j: Web3j = Web3j.build(HttpService("https://eth-mainnet.g.alchemy.com/v2/KEY"))

// JSON-RPC методы как future-friendly Request<Response>:
val blockNum: BigInteger = web3j.ethBlockNumber().send().blockNumber
val gasPrice: BigInteger = web3j.ethGasPrice().send().gasPrice
val nonce: BigInteger = web3j.ethGetTransactionCount(address, "pending").send().transactionCount
```

`.send()` — синхронный вызов. `.sendAsync()` — `CompletableFuture<T>`.

### 6.2 Credentials и Bip32ECKeyPair

```kotlin
import org.web3j.crypto.Credentials
import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.Bip32ECKeyPair
import org.web3j.crypto.MnemonicUtils

// Из приватного ключа (hex string):
val cred = Credentials.create("0x...")

// Из мнемоники + path:
val seed = MnemonicUtils.generateSeed(mnemonic, passphrase)
val master: Bip32ECKeyPair = Bip32ECKeyPair.generateKeyPair(seed)
val path = intArrayOf(44 or HARDENED, 60 or HARDENED, 0 or HARDENED, 0, userId.toInt())
val child: Bip32ECKeyPair = Bip32ECKeyPair.deriveKeyPair(master, path)
val cred = Credentials.create(child)

// Что внутри:
cred.address          // "0x..." адрес
cred.ecKeyPair.privateKey   // BigInteger
cred.ecKeyPair.publicKey    // BigInteger (для secp256k1: X||Y объединённые)
```

### 6.3 Keys utility

```kotlin
import org.web3j.crypto.Keys

// Из публичного ключа в адрес:
val addressHex: String = Keys.getAddress(publicKey)   // 40 chars без "0x"
val checksumed: String = Keys.toChecksumAddress("0x$addressHex")
```

### 6.4 Numeric utility

```kotlin
import org.web3j.utils.Numeric

Numeric.hexStringToByteArray("0xabcd")    // → byte[]
Numeric.toHexString(byteArray)             // → "0xabcd"
Numeric.decodeQuantity("0x1f")             // → BigInteger(31)
Numeric.encodeQuantity(BigInteger.TEN)     // → "0xa"
Numeric.cleanHexPrefix("0xabcd")           // → "abcd"
```

### 6.5 RawTransaction + TransactionEncoder

```kotlin
import org.web3j.crypto.RawTransaction
import org.web3j.crypto.TransactionEncoder

// Legacy:
val tx = RawTransaction.createTransaction(
    nonce,
    gasPrice,
    gasLimit,
    toAddress,
    value,
    data
)

// EIP-1559:
val tx1559 = RawTransaction.createTransaction(
    chainId,
    nonce,
    gasLimit,
    toAddress,
    value,
    data,
    maxPriorityFeePerGas,
    maxFeePerGas
)

// Подпись:
val signedBytes = TransactionEncoder.signMessage(tx, chainId, credentials)
val signedHex = Numeric.toHexString(signedBytes)

// Отправка:
val resp = web3j.ethSendRawTransaction(signedHex).send()
val txHash = resp.transactionHash
```

### 6.6 Function + Encoder/Decoder

```kotlin
import org.web3j.abi.FunctionEncoder
import org.web3j.abi.FunctionReturnDecoder
import org.web3j.abi.datatypes.Function
import org.web3j.abi.datatypes.Address
import org.web3j.abi.datatypes.generated.Uint256
import org.web3j.abi.TypeReference

// Кодирование вызова:
val fn = Function(
    "transfer",
    listOf(Address(recipient), Uint256(amount)),
    emptyList()
)
val data: String = FunctionEncoder.encode(fn)   // "0xa9059cbb000..."

// Eth_call для view-функций:
val balanceCall = Function(
    "balanceOf",
    listOf(Address(addr)),
    listOf(object : TypeReference<Uint256>() {})
)
val callData = FunctionEncoder.encode(balanceCall)
val response: EthCall = web3j.ethCall(
    Transaction.createEthCallTransaction(null, contractAddress, callData),
    DefaultBlockParameter.valueOf("latest")
).send()
val decoded = FunctionReturnDecoder.decode(response.value, balanceCall.outputParameters)
val balance = (decoded[0] as Uint256).value
```

### 6.7 EthFilter

```kotlin
import org.web3j.protocol.core.methods.request.EthFilter
import org.web3j.protocol.core.DefaultBlockParameter

val filter = EthFilter(
    DefaultBlockParameter.valueOf(fromBlock.toBigInteger()),
    DefaultBlockParameter.valueOf(toBlock.toBigInteger()),
    contractAddress  // или List<String> для нескольких
)
filter.addSingleTopic(TRANSFER_EVENT_TOPIC)
// addOptionalTopics(t1, t2, t3) для OR-фильтра по топику

val response = web3j.ethGetLogs(filter).send()
for (logResult in response.logs) {
    val log = logResult.get() as Log
    // log.topics, log.data, log.transactionHash, log.blockNumber, log.logIndex
}
```

### 6.8 ContractGasProvider

Утилита для динамической оценки gas. Не используем напрямую, но web3j contracts wrappers требуют её:
```kotlin
val gasProvider = StaticGasProvider(gasPrice, gasLimit)
// Или динамический:
class CustomGasProvider(private val web3j: Web3j) : ContractGasProvider {
    override fun getGasPrice(): BigInteger = web3j.ethGasPrice().send().gasPrice
    override fun getGasLimit(): BigInteger = BigInteger.valueOf(200_000)
    override fun getGasPrice(contractFunc: String) = gasPrice
    override fun getGasLimit(contractFunc: String) = gasLimit
}
```

---

## VII. Production concerns

### 7.1 Nonce gap problem

**Симптом**: ты подписал tx с nonce=10, она зависла; следующая tx с nonce=11 застряла, ждёт 10.

**Причины**:
- Слишком низкий gasPrice (на Legacy) или maxFeePerGas (на EIP-1559).
- Сетевой timeout до broadcast.

**Решение — replace-by-fee**:
1. Подписать **новую** tx с тем же nonce=10.
2. gasPrice ≥ 110% от старой (или maxPriorityFeePerGas ≥ 110%).
3. Послать. Майнеры заменят старую новой.

Если хочешь **отменить** tx — подпиши zero-value tx с тем же nonce и более высоким gas (отправляешь себе пустую).

### 7.2 Reorg detection

Реорг = блокчейн "забыл" последние N блоков. Транзакции в них исчезают.

**Защита**:
- Не считать tx финальной до N confirmations (12 для ETH, 20 для TRX).
- Периодически сверять `getBlockByHash(stored_block_hash)` для confirmed депозитов — если несовпадение, помечать FAILED.

**Глубина реорга в реальности**:
- Ethereum mainnet: реоргов >2 блоков — почти не бывает (PoS финальность).
- Polygon: реорги до 32 блоков. 128+ confirmations рекомендованы для крупных сумм.
- Tron: реоргов практически не бывает (DPoS, 27 валидаторов, финальность за 19 блоков).

### 7.3 RPC failover

Single point of failure — твой провайдер (Alchemy). Если он лёг — депозиты не детектятся.

**Решение**:
```kotlin
class FailoverWeb3j(private val primary: Web3j, private val backup: Web3j) {
    fun <T> call(action: (Web3j) -> T): T = try {
        action(primary)
    } catch (e: Exception) {
        log.warn("primary RPC failed, trying backup: {}", e.message)
        action(backup)
    }
}
```

Список **публичных RPC** для каждой сети:
- ETH: Alchemy, Infura, QuickNode, PublicNode (`https://ethereum.publicnode.com`), Ankr.
- Polygon: PolygonRpc, Alchemy, Ankr.
- Tron: TronGrid, TronStack, NowNodes.

### 7.4 Gas estimation strategies

**Стратегия 1: эмулировать (eth_estimateGas)**
- Точно.
- Может упасть при недостатке баланса для имитации.
- Умножать на 1.2 для safety.

**Стратегия 2: статичный лимит**
- ERC-20 transfer: 100,000 газа всегда хватит.
- Простой ETH send: 21,000.
- Forwarder deploy + flush: 200,000.
- Меньше API-запросов.

**Стратегия 3: гибрид**
- Кешируй среднее по типу операции.
- Перепроверяй раз в N tx.

### 7.5 Connection management

Web3j `HttpService` использует OkHttp под капотом. Дефолтные таймауты:
```
connectTimeout: 10 секунд
readTimeout: 10 секунд
```

Под высокую нагрузку:
```kotlin
val client = OkHttpClient.Builder()
    .connectTimeout(5, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS)
    .writeTimeout(15, TimeUnit.SECONDS)
    .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
    .build()
val httpService = HttpService("https://...", client, false)
val web3j = Web3j.build(httpService)
```

---

## VIII. Численные параметры (cheat sheet)

### Decimals
- USDT-ETH: **6**, USDT-TRX: **6**, USDC-ETH: **6**, USDC-TRX: **6**, USDC-Polygon: **6**
- ETH native: **18**, TRX native: **6**
- WBTC: **8**, DAI: **18**, MATIC: **18**

### Gas / Energy типичный расход
| Операция | ETH gas | TRX energy | TRX bandwidth |
|---|---|---|---|
| Native transfer | 21,000 | 0 | ~270 |
| ERC-20/TRC-20 transfer | 45,000-70,000 | ~32,000 | ~340 |
| ERC-20 approve | 50,000 | ~25,000 | ~340 |
| Forwarder deploy | 80,000-120,000 | ~150,000 | — |
| Forwarder flush | 50,000 | ~32,000 | — |

### Confirmation targets
| Сеть | Block time | Conf для $1k | Conf для $100k |
|---|---|---|---|
| Ethereum | 12s | 12 | 64 |
| Polygon | 2s | 64 | 256 |
| Tron | 3s | 20 | 64 |
| BSC | 3s | 15 | 64 |

### Известные контракты (mainnet)
```
USDT ERC-20:    0xdAC17F958D2ee523a2206206994597C13D831ec7
USDC ERC-20:    0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48
USDT TRC-20:    TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t
USDC TRC-20:    TEkxiTehnzSmSe2XqrBj4w32RUN966rdz8
USDT Polygon:   0xc2132D05D31c914a87C6611C10748AEb04B58e8F
USDC Polygon:   0x2791Bca1f2de4661ED88A30C99A7a9449Aa84174
```

### Test networks
- **Sepolia** (ETH testnet): chainId 11155111, USDT тут не торгуется но есть тестовые USDC
- **Polygon Amoy** (Polygon testnet): chainId 80002
- **Tron Nile** (testnet): https://api.nileex.io, префикс адреса 0xa0

### Стандартные топики событий
```
Transfer(address,address,uint256):
  0xddf252ad1be2c89b69c2b068fc378daa952ba7f163c4a11628f55a4df523b3ef

Approval(address,address,uint256):
  0x8c5be1e5ebec7d5bd14f71427d1e84f3dd0314c0f7b2291e5b200ac8c7c3b925
```

---

## IX. Roadmap — что и как реализовывать дальше

### Матрица покрытия

| Тема | Готово | Этап | Где код |
|---|---|---|---|
| BIP39 + BIP44 деривация | ✅ | Stage 1 | `CryptoMasterSeedServiceImpl` |
| ETH-адреса (keccak256 + EIP-55) | ✅ | Stage 1 | `CryptoEthAddressGeneratorImpl` |
| TRX-адреса (sha256 + Base58Check) | ✅ | Stage 1 | `CryptoTrxAddressGeneratorImpl` |
| `eth_getLogs` мониторинг | ✅ | Stage 2 | `CryptoEthDepositMonitorImpl` |
| TronGrid events мониторинг | ✅ | Stage 2 | `CryptoTrxDepositMonitorImpl` |
| Confirmation tracking | ✅ | Stage 2 | оба монитора, метод `processPending` |
| USD-эквивалент при зачислении | ✅ | Stage 2 | `CryptoBalanceServiceImpl.creditDeposit` |
| Sync state (last block) | ✅ | Stage 2 | `CryptoSyncState` entity |
| **ABI-encoding `transfer()`** | ❌ | Stage 3 | будущий `CryptoEthSweepServiceImpl` |
| **EIP-1559 транзакции** | ❌ | Stage 3 | там же |
| **Nonce manager** | ❌ | Stage 3 | будущий `CryptoNonceManager` |
| **Tron tx signing локально** | ❌ | Stage 3 | будущий `CryptoTrxSignerService` |
| **Stake 2.0 + delegate energy** | ❌ | Stage 3 (опц.) | будущий `CryptoTrxStakingService` |
| Forwarder + CREATE2 | ❌ | Stage 3b (отложено) | требует Solidity + аудит |
| Reorg detection | ❌ | hardening | блочный hash verification |
| RPC failover | ❌ | hardening | wrapper над Web3j |
| Replace-by-fee | ❌ | hardening | nonce-aware retry |

### 9.1 План реализации Stage 3 (EOA sweep)

Файлы которые мы напишем:

```
service/
  CryptoSweepService.kt              — интерфейс (общий для ETH/TRX)
  CryptoNonceManager.kt              — централизованная выдача nonce
  CryptoTrxSignerService.kt          — локальная подпись Tron-транзакций

service/impl/
  CryptoEthSweepServiceImpl.kt       — sweep на EVM (web3j)
  CryptoTrxSweepServiceImpl.kt       — sweep на Tron (REST + локальная подпись)
  CryptoNonceManagerImpl.kt
  CryptoTrxSignerServiceImpl.kt

schedulers/
  CryptoSweepScheduler.kt            — @Scheduled, проверка порогов
```

#### Алгоритм EVM sweep (одна итерация)

```
INPUT: CryptoDeposit deposit (status=CREDITED, ETH)

1. Загрузить hot_wallet credentials (CryptoHotWalletService)
2. Получить privateKey деривацией для deposit.cryptoAddress.derivationIndex
3. balance = web3j.ethCall(USDT.balanceOf(deposit.address)) — проверить on-chain баланс
4. Если balance < threshold → пропустить (не пора свипать)
5. Если на user-адресе нет ETH:
   a. estimateGas для transfer = ~70000
   b. gasPriceMax = maxFeePerGas из eth_feeHistory * 1.5
   c. ethNeeded = 70000 * gasPriceMax + margin
   d. Подписать (от имени hot_wallet) tx{to=deposit.address, value=ethNeeded}
   e. Отправить, дождаться confirmation
6. Подписать (от имени user_address) tx{
     type: 2 (EIP-1559),
     to: USDT_contract,
     data: abi(transfer(hot_wallet, balance)),
     maxPriorityFeePerGas, maxFeePerGas,
     gasLimit: estimateGas * 1.2,
     nonce: nonceManager.acquire(user_address)
   }
7. eth_sendRawTransaction → получить txHash
8. UPDATE CryptoDeposit SET status=SWEEPING, sweepTxHash=txHash WHERE id=?
9. Поллинг receipt:
   a. eth_getTransactionReceipt(txHash) каждые 15s
   b. Когда есть и status=0x1 → SWEPT, sweptAt=now
   c. Если status=0x0 (failed) или timeout 1 час → FAILED, ручной разбор
```

**Gotchas в этом алгоритме**:

1. **Шаг 5d** — top-up может застрять. Нужен `replace-by-fee` если за 10 минут не подтвердился.
2. **Шаг 6 nonce** — если несколько deposits на одном user_address, nonceManager должен выдавать строго последовательные. Параллельный sweep одного адреса → коллизия.
3. **Шаг 6 gasLimit** — USDT-контракт делает SSTORE в скрытое поле "isBlacklisted" → реальный газ может скакать. Запас ×1.2 минимум.
4. **Шаг 9 retry** — receipt может вернуться `null` если tx ещё не в блоке. Это **не ошибка**, продолжать поллинг.

#### Алгоритм TRX sweep

```
INPUT: CryptoDeposit deposit (status=CREDITED, TRX)

1. Загрузить privateKey для user_address из mnemonic
2. balance = TronGrid /wallet/triggerconstantcontract — USDT.balanceOf(user_address)
3. Если balance < threshold → пропустить
4. Проверить energy на user_address (POST /wallet/getaccountresource)
5. Если energy < 32000:
   a. (Опция A — staking) hot_wallet делегирует energy
      POST /wallet/delegateresource → подписать → broadcast
   b. (Опция B — burn TRX) перевести 30 TRX на user_address
      POST /wallet/createtransaction (TRX transfer) → подписать → broadcast
6. Сформировать TRC-20 transfer:
   a. POST /wallet/triggersmartcontract
      body: { owner: user_hex, contract: USDT_hex, function_selector: "transfer(address,uint256)",
              parameter: hex(hot_wallet_padded || amount_padded), fee_limit: 100_000_000 }
   b. Получить response.transaction (raw_data + raw_data_hex)
7. Подписать локально:
   a. txID = sha256(hex_decode(raw_data_hex))
   b. signature = ECDSA_sign(txID, user_privateKey)   ← важно: НЕ keccak256, а sha256!
   c. signedTx = { ...response.transaction, signature: [hex(signature)] }
8. POST /wallet/broadcasttransaction → получить { result: true, txid }
9. UPDATE deposit SET status=SWEEPING, sweepTxHash=txid
10. Поллинг: POST /wallet/gettransactioninfobyid каждые 10s
    a. Если есть и receipt.result=SUCCESS → SWEPT
    b. Если FAILED → разбор
```

**Gotchas Tron sweep**:

1. **Шаг 7a** — txID это **sha256**, не **keccak256**. Если перепутать — подпись будет невалидна.
2. **Шаг 5a delegate** — после успешного sweep нужно **отозвать** энергию (`UnDelegateResource`), иначе она "залипает" на user_address.
3. **Шаг 6 fee_limit** — это **верхний лимит**, реально израсходуется energy. Если у адреса нет energy и нет TRX — tx упадёт в `OUT_OF_ENERGY`.
4. **Шаг 8 broadcasting** может вернуть `result: false` с code REE → tx уже broadcasting, не ошибка.

### 9.2 План реализации Stage 4 (Withdrawal)

```
controller/
  CryptoWalletController.kt          — добавить endpoint POST /wallet/withdraw
  CryptoAdminController.kt           — admin approve/reject

service/
  CryptoWithdrawalService.kt + Impl  — основная логика

dto/
  CryptoWithdrawalRequestDto.kt      — { network, token, toAddress, amount }
  CryptoWithdrawalDto.kt             — список выводов в UI
```

#### Жизненный цикл withdrawal

```
1. User: POST /wallet/withdraw { network=TRX, token=USDT, toAddress=Tx..., amount=50 }
2. CryptoWithdrawalService.create():
   a. Валидация toAddress по формату сети
   b. fee = calculateFee(network, amount)  // газ + project margin
   c. totalCharge = amount + fee
   d. require(UserBalance.availableAmount >= totalCharge)
   e. CryptoBalanceService.reserveForWithdrawal:
      UserBalance.availableAmount -= totalCharge
      UserBalance.pendingAmount += totalCharge
   f. INSERT CryptoWithdrawal (status=REQUESTED)
3. Если autoApproveThreshold > amount_usd:
      status = APPROVED, approvedBy = SYSTEM
   иначе: ждём админа
4. CryptoAdminController.approve(withdrawalId) или reject(withdrawalId, reason)
5. CryptoWithdrawalProcessor (scheduler, аналогично sweep):
   a. WHERE status=APPROVED
   b. Подписать tx от hot_wallet → toAddress (величина amount, fee остаётся у нас)
   c. UPDATE status=PROCESSING, txHash
   d. Поллинг → SUCCESS → status=COMPLETED
   e. Записать BalanceTransaction (-totalCharge, type=CRYPTO_WITHDRAWAL)
   f. UserBalance.pendingAmount -= totalCharge
6. При reject/failed: вернуть pending → available
```

#### Расчёт fee (динамический)

```kotlin
fun calculateFee(network, token, amount): BigDecimal {
    val gasEstimate = when(network) {
        ETH -> 70000 * currentMaxFeePerGas() * ethUsdPrice()  // ~$5
        TRX -> 9 * trxUsdPrice()                              // ~$1.30
    }
    val safetyMargin = 1.5  // на случай скачка газа
    val projectMargin = 0.5  // $0.50 нам
    return BigDecimal(gasEstimate * safetyMargin + projectMargin)
}

// UI показывает: "К получению 50 USDT, fee 7.50 USDT"
```

### 9.3 Production hardening

#### Reorg detection

После того как депозит CREDITED, периодически (~раз в час) проверяем что блок, в котором был tx, всё ещё в каноничной цепочке:

```kotlin
fun checkForReorg(deposit: CryptoDeposit) {
    val onchainBlock = web3j.ethGetBlockByNumber(deposit.blockNumber, false).send().block
    if (onchainBlock.hash != deposit.recordedBlockHash) {
        // Реорг! Откатить кредит:
        UserBalance.availableAmount -= deposit.amountUsd
        BalanceTransaction(-amountUsd, type=ADJUSTMENT, ref=deposit)
        deposit.status = FAILED
        deposit.failureReason = "Block reorg detected"
    }
}
```

Чтобы это работало, в `CryptoDeposit` надо добавить поле `recordedBlockHash`.

#### Replace-by-fee для зависших tx

```kotlin
fun resubmitIfStuck(originalTxHash: String, txInfo: TxRecord) {
    val receipt = web3j.ethGetTransactionReceipt(originalTxHash).send().result
    if (receipt != null) return  // tx прошла

    val now = Instant.now()
    if (Duration.between(txInfo.submittedAt, now) < Duration.ofMinutes(10)) return

    // Пересоздаём с тем же nonce и +20% gas
    val newTx = txInfo.tx.copy(
        maxPriorityFeePerGas = txInfo.tx.maxPriorityFeePerGas * 12 / 10,
        maxFeePerGas = txInfo.tx.maxFeePerGas * 12 / 10,
    )
    val signed = TransactionEncoder.signMessage(newTx, chainId, hotWalletCredentials)
    val newHash = web3j.ethSendRawTransaction(toHex(signed)).send().transactionHash

    txInfo.replacementTxHash = newHash
    txInfo.replacementSubmittedAt = now
}
```

Запускать раз в 5 минут.

#### RPC failover

Простой round-robin:
```kotlin
class FailoverWeb3jProvider(private val endpoints: List<String>) {
    private val clients = endpoints.map { Web3j.build(HttpService(it)) }
    private val index = AtomicInteger(0)

    fun <T> exec(op: (Web3j) -> T): T {
        var lastError: Exception? = null
        repeat(clients.size) {
            val i = index.getAndIncrement() % clients.size
            try {
                return op(clients[i])
            } catch (e: Exception) {
                lastError = e
                log.warn("RPC #{} failed, trying next", i)
            }
        }
        throw lastError ?: IllegalStateException("no clients")
    }
}
```

---

## X. Production security checklist

Серьёзно: каждый пункт — это известная атака, через которую кто-то теряет деньги.

### 10.1 Хранение ключей

- [ ] **Mnemonic mnemonic** в **AWS KMS** / **HashiCorp Vault** / **GCP Secret Manager**, не в ENV файлах в проде
- [ ] **Restricted IAM** — только сервис-аккаунт бекенда может читать. Никто из людей.
- [ ] **Audit log** — каждое обращение к KMS логируется и алёртится
- [ ] **Backup mnemonic** — хотя бы 2 копии в физически разнесённых местах (один в банковской ячейке)
- [ ] **Hot wallet** имеет **отдельный** приватный ключ, **не из mnemonic** (компромисс mnemonic не должен сразу давать hot wallet)
- [ ] **Cold wallet** — приватка **никогда** не была на сервере. Подпись только через hardware wallet (Ledger).
- [ ] **No private keys in logs** — хотя бы тесты на регулярные выражения вроде `0x[0-9a-f]{64}` в логах

### 10.2 Multi-sig для крупных операций

- [ ] **Cold → Hot переводы** требуют 2-из-3 подписей (например ты + сооснователь + страховой ключ)
- [ ] **Withdrawal > $10k** — ручное одобрение в админке + повторный подтверждающий звонок
- [ ] **Изменение конфига** — отдельный процесс, не через прод-бекенд
- [ ] **Замена hot wallet адреса** — отдельный manual deploy, не runtime config

Реализация multi-sig: Gnosis Safe (открытый стандарт) или собственный простой 2-of-3 контракт.

### 10.3 Monitoring & alerts

Все эти метрики должны быть в Grafana/Datadog + PagerDuty:

- [ ] **Соответствие двух слоёв** — `sum(user_balances) ?= on-chain balance`. Расхождение → крит-алёрт.
- [ ] **Отставание sync state** — `now - syncState.lastSyncedAt > 5min` → warning.
- [ ] **Failed sweeps** — счётчик `status=FAILED` в час.
- [ ] **Pending withdrawals** — алёрт если > 10 в очереди (заблокированы админ).
- [ ] **Hot wallet balance** — алёрт если ETH < 0.05 (нужно для газа) или TRX < 500.
- [ ] **Аномальный депозит** — > $5000 на новый user → ручной review.
- [ ] **Gas price spike** — если maxFeePerGas > 100 gwei → отложить sweep.
- [ ] **RPC error rate** — если > 5% запросов фейлятся → failover.

### 10.4 Backup & recovery

- [ ] **Снапшоты БД** ежедневно, хранение 30 дней. Включают `crypto_*` таблицы.
- [ ] **Point-in-time-recovery** для PostgreSQL — на случай отката после инцидента.
- [ ] **Mnemonic backup** в 3 копиях: офис-сейф, банк-ячейка, у сооснователя.
- [ ] **Disaster recovery план** — за сколько часов можно поднять полную копию системы с нуля? Цель: 4 часа.
- [ ] **Регулярные drills** — раз в квартал поднимаем staging из snapshot, проверяем целостность.

### 10.5 Incident response

- [ ] **Kill switch** — runtime-флаг, который **выключает** sweep и withdrawals (не пускает новые tx). Активируется одной командой.
- [ ] **Замораживание адреса** — список заблокированных (compromised) addresses, для которых ничего не делаем.
- [ ] **War room процедура** — кто звонится при инциденте, кто принимает решения, кто говорит с пользователями.
- [ ] **Post-mortem template** — после каждого инцидента документация: что, когда, почему, как избежали в будущем.

---

## XI. Gotchas и pitfalls

Конкретные ошибки, которые делают почти все, кто пишет крипто-код впервые.

### 11.1 Криптография

- **SHA-3 vs Keccak**. Все используют слово "SHA-3" имея в виду keccak256. Стандартный java SHA-3 NIST даст **другой** результат. В web3j — `Hash.sha3()` это **keccak**, не SHA-3. Если используешь сторонную либу — проверяй.
- **Tron use sha256, не keccak256** для txID. ETH — keccak256. Перепутаешь — все подписи невалидны.
- **Низкий S в подписи** (BIP-62). Без этого fix `s := n - s if s > n/2` подпись будет принята но **другой узел** может отвергнуть.
- **Recovery ID**. ECDSA даёт {r, s}, но это **2 разных публичных ключа** дают одинаковую подпись. Recovery ID (0 или 1) указывает какой именно. В Ethereum это часть `v`.

### 11.2 Адреса

- **Lowercase vs Checksum**. `0xabc` и `0xAbC` — это **один и тот же** адрес, но `0xAbC` неправильный checksum (если правильный — `0xAbc`). Софт может ругаться. Хорошая практика: сравнивать через `address.lowercase()`.
- **Tron addresses в логах TronGrid**: иногда base58 (`T...`), иногда hex (`41...`). Иногда даже без префикса `41` (просто 40 hex). Защищаться нормализацией.
- **EIP-55 на coпоставлении**. Не сравнивай адреса с разным casing. Всегда нормализуй: `addressA.lowercase() == addressB.lowercase()`.

### 11.3 Транзакции

- **Nonce gap = stuck tx**. Если ты послал tx с nonce=10 и она зависла, tx с nonce=11 не выйдет в блок пока не разрешится 10-я.
- **gasLimit ≠ gas_used**. gasLimit это **верхняя граница** (сколько готов потратить). Реально использовано меньше. Но если tx выйдет за gasLimit — **revert, газ всё равно списан**.
- **estimateGas симулирует на текущем состоянии**. Если между estimateGas и реальной отправкой состояние изменилось (другие tx), реальный gas может быть выше → revert.
- **Replace-by-fee minimum +10%**. Если меньше — нода не примет replace.
- **Receipts могут возвращать null** некоторое время после broadcasting. Нормально, не считать ошибкой первые 30 секунд.
- **Pending tx считаются для nonce**, но не для balance. Если ты послал 5 tx, у каждой по 0.01 ETH, а в кошельке только 0.03 — последние tx упадут на стадии исполнения.

### 11.4 ERC-20 quirks

- **USDT (Tether) специально не следует ERC-20 строго**: его `transfer` не возвращает `bool`. Использовать SafeERC20 (или работать с raw bytes).
- **USDT contract имеет `pause`** — Tether может заморозить переводы globally. Это **известный риск** USDT.
- **Adding tokens to balance** в USDT contract — отдельный mechanism (multi-sig у Tether). Не путать с обычным `transfer`.
- **decimals разные**: USDC = 6, DAI = 18. Если умножишь $1 USDC на 10^18 — будешь спамить $10^12 транзакции.
- **`approve(spender, max)` сбрасывается каждый раз**. Не накапливаться "100 + 100 = 200". Reset to max recommended.

### 11.5 Tron specifics

- **Bandwidth исчерпался → TRX сжигается** (~$0.30). Если у адреса 0 TRX и 0 bandwidth — tx упадёт в `BANDWITH_ERROR`.
- **Energy decay**. Не использованная сегодня energy не накапливается — на следующий день освобождается заново. Stake одной величины даёт фикс energy в день.
- **Stake 1.0 vs Stake 2.0**. Tron поддерживает оба. Stake 2.0 (FreezeBalanceV2) рекомендован для нового кода — поддерживает delegation. Старые транзакции FreezeBalance деприкейтнуты.
- **expiration**. Tron tx имеет поле `expiration`. По умолчанию ~1 минута. Если ты подписал и заполз в "паузу" из-за рестарта — tx expires до broadcasting.
- **Active vs inactive address**. Новый адрес "неактивен" пока кто-то не отправит на него TRX или TRC-20. Активация стоит ~1 TRX от отправителя. Это **прозрачно** для приёма, но удивит при первом исходящем (нужен extra TRX).

### 11.6 Database / state

- **Race на UserBalance**. Без `@Version` (optimistic locking) или `SELECT FOR UPDATE` параллельные кредиты могут терять обновления. Мы уже используем `@Version`.
- **At-least-once detection** — монитор может детектить tx дважды (например при рестарте). Защита: unique constraint `(network, tx_hash, log_index)`.
- **Транзакция отменена** после credit. Решение: reorg detection (Section 9.3), статус ADJUSTMENT в BalanceTransaction.
- **Inconsistent reads** — если читать UserBalance и сразу делать UPDATE без транзакции, между read и update другой поток может изменить. Всегда `@Transactional` для check-and-update.

### 11.7 Network / infrastructure

- **Alchemy/Infura rate limits**. Free tier ~300 req/day, paid ~1k-100k req/sec. Под мониторинг нужно paid.
- **TronGrid rate limit без API key** — 15 req/sec. С key — 100 req/sec. Получить key обязательно для production.
- **RPC может возвращать stale data** — особенно при failover между несинхронизированными нодами. Защита: сверять `eth_blockNumber` между запросами.
- **Eth_getLogs может таймаутить** на широких диапазонах — 500-1000 блоков максимум на запрос (см. лимиты).

---

## XII. Глоссарий

Быстрый lookup терминов.

| Термин | Краткое определение |
|---|---|
| **Account abstraction** | EIP-4337 — концепция smart-contract wallets как primary user account. Не используем сейчас. |
| **ABI** | Application Binary Interface — формат кодирования вызовов функций контракта в bytes. |
| **AddressDriver** | Не используем — устаревший термин из старых wallet архитектур. |
| **Bandwidth (Tron)** | Ресурс для byte-size транзакций. 600 в сутки бесплатно. |
| **base58** | Кодирование байт в строку без 0/O/I/l (визуально однозначных). Используется в Tron + Bitcoin. |
| **baseFeePerGas** | Динамическая базовая цена газа в EIP-1559, сжигается. |
| **BIP-32** | Стандарт деривации иерархических ключей. |
| **BIP-39** | Стандарт мнемоник (12/24 слова → seed). |
| **BIP-44** | Стандарт BIP-32 путей: `m/purpose'/coin_type'/account'/change/index`. |
| **calldata** | Байты, которые передаются в вызове функции контракта. `selector + arguments_abi_encoded`. |
| **chain_id** | Уникальный номер сети. ETH=1, BSC=56, Polygon=137, Arbitrum=42161. |
| **Cold wallet** | Приватный ключ оффлайн, безопасное хранение. |
| **Confirmation** | Сколько блоков было после блока с этой tx. После 12 (ETH) tx считается финальной. |
| **CREATE** | EVM-опкод деплоя контракта. Адрес = hash(deployer, nonce). |
| **CREATE2** | EVM-опкод детерминированного деплоя. Адрес = hash(0xff, deployer, salt, code). |
| **Credentials** | web3j-обёртка над приватным ключом + соответствующим адресом. |
| **Custodial** | Платформа держит ключи пользователей. Противоположность — non-custodial (MetaMask). |
| **DEX** | Decentralized exchange (Uniswap, PancakeSwap). Не используем. |
| **ECDSA** | Elliptic Curve Digital Signature Algorithm. Алгоритм подписи. |
| **Energy (Tron)** | Ресурс для смарт-контрактных операций. Только из staking. |
| **EOA** | Externally Owned Account — обычный адрес, контролируемый приватным ключом (vs контракт). |
| **EIP-155** | Replay protection. Включает chain_id в подпись. |
| **EIP-1559** | Тип транзакции с baseFee + priorityFee (вместо gasPrice). |
| **ERC-20** | Стандарт fungible token на Ethereum. |
| **EVM** | Ethereum Virtual Machine. Также используется в Polygon, BSC, Arbitrum и т.д. |
| **Forwarder** | Минимальный контракт, перенаправляющий входящие токены на hot wallet. |
| **Frozen TRX** | TRX, заблокированный для получения energy/bandwidth. |
| **Gas** | Единица вычислительной работы в EVM. Каждый opcode стоит газ. |
| **gasLimit** | Максимум газа, который ты готов заплатить за tx. |
| **HD-кошелёк** | Hierarchical Deterministic — все ключи из одного seed детерминированно. |
| **Hot wallet** | Приватный ключ доступен runtime для подписи. |
| **HSM** | Hardware Security Module — железо для хранения ключей. |
| **init code** | bytecode, исполняемый при деплое контракта; возвращает runtime code. |
| **Keccak-256** | Хеш-функция Ethereum (НЕ финализированный SHA-3, см. секцию I.4). |
| **L1, L2** | Layer 1 = базовый блокчейн (ETH mainnet). Layer 2 = "поверх" L1 (Optimism, Arbitrum). |
| **Mempool** | Pool неподтверждённых транзакций, ожидающих включения в блок. |
| **Mnemonic** | Человеко-читаемое представление seed (12/24 слова BIP-39). |
| **Nonce** | Счётчик tx у адреса. Защита от replay + ordering. |
| **PBKDF2** | Password-Based Key Derivation. Слой замедления для атаки brute-force. |
| **PoS, PoW** | Proof of Stake / Work — алгоритмы консенсуса. ETH сейчас PoS. |
| **RLP** | Recursive Length Prefix — формат сериализации Ethereum. |
| **Receipt** | Результат tx после исполнения: status, gasUsed, logs. |
| **Reorg** | Reorganization — сеть переписывает последние блоки. |
| **runtime code** | Bytecode, который остаётся на блокчейне после деплоя. |
| **Salt** | Произвольное значение, влияющее на CREATE2-адрес (мы используем user.id). |
| **secp256k1** | Эллиптическая кривая, используемая Ethereum/Tron/Bitcoin. |
| **SELFDESTRUCT** | EVM-опкод, уничтожающий контракт + возвращающий газ. Постепенно депрекейтнут. |
| **SLOAD/SSTORE** | EVM-опкоды чтения/записи storage. SSTORE — самый дорогой опкод. |
| **smart contract** | Программа на блокчейне с собственным адресом и состоянием. |
| **Solidity** | Язык программирования для EVM. |
| **State** | Снимок данных блокчейна на конкретном блоке (балансы, контракты, их storage). |
| **Sweep** | Перевод средств с user-адреса на hot wallet (консолидация). |
| **TRC-20** | Стандарт fungible token на Tron (≈ ERC-20). |
| **TRX** | Нативная монета Tron сети. |
| **TVM** | Tron Virtual Machine, аналог EVM. |
| **USDT/USDC** | Стейблкоины, привязанные к доллару. Существуют на разных сетях. |
| **Wallet** | Software/hardware, управляющее ключами. Не путать с "адресом". |

---

## XIII. Источники для углубления

Если нужно копнуть глубже:

- **Ethereum Yellow Paper** (https://ethereum.github.io/yellowpaper/paper.pdf) — формальная спецификация EVM.
- **EIPs** (https://eips.ethereum.org/) — все стандарты: 155 (replay), 1559 (fees), 2930 (access list), 4337 (account abstraction).
- **Bitcoin BIPs** (https://github.com/bitcoin/bips) — BIP-32, 39, 44 (HD-кошельки) живут здесь, не в Ethereum-доках.
- **Tron Protocol Docs** (https://tronprotocol.github.io/documentation-en/) — формат tx, ресурсы, staking.
- **TronGrid API Reference** (https://developers.tron.network/reference) — список всех REST endpoints.
- **web3j Documentation** (https://docs.web3j.io/) — Java/Kotlin клиент.
- **OpenZeppelin Contracts** (https://github.com/OpenZeppelin/openzeppelin-contracts) — аудированные базовые контракты, в т.ч. ERC-20 эталоны.
- **solidity-lang** (https://docs.soliditylang.org/) — справочник Solidity.

---

*Конец справочника. Следующая итерация — обновление после реализации Stage 3.*
