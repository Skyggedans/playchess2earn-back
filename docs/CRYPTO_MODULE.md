# Crypto Wallet Module

Документ описывает крипто-модуль бекенда PlayChess2Earn — кастодиальный кошелёк для приёма депозитов и контролируемого вывода стейблкоинов (USDT, USDC) в сетях Ethereum и Tron.

Документ обновляется при каждом этапе работы. Используется как:
- Контекст для AI-ассистентов при продолжении работы
- Onboarding-документация для разработчиков

---

## 1. Высокоуровневая цель

Построить сервис, который:

1. **Выдаёт пользователям уникальные адреса** для пополнения баланса в USDT / USDC (Ethereum и Tron).
2. **Контролирует приватные ключи централизованно** — пользователь видит только адрес, но не может вывести средства напрямую через блокчейн.
3. **Зачисляет депозиты на внутренний баланс** в USD после подтверждения транзакции в блокчейне.
4. **Принимает запросы на вывод** от пользователей, но фактическая отправка средств — только после одобрения системой/админом.
5. **Интегрируется с существующей сущностью баланса** (`MoneyService`), который пополняется как из крипты, так и потом из фиатных шлюзов.

---

## 2. Архитектура

### 2.1 Принцип: HD Wallet (BIP32/BIP39/BIP44)

Используется иерархический детерминированный кошелёк. Одна **мастер-фраза (mnemonic, 24 слова)** генерирует **миллиарды адресов** через стандартизированную деривацию ключей.

```
CRYPTO_MASTER_MNEMONIC (env, секрет)
        │
        ▼
   BIP39: mnemonic → seed (64 байта)
        │
        ▼
   BIP32: seed → master HD ключ
        │
        ├── derive m/44'/60'/0'/0/{userIndex}  → ETH адрес
        │   (используется для USDT-ERC20 и USDC-ERC20)
        │
        └── derive m/44'/195'/0'/0/{userIndex} → TRX адрес
            (используется для USDT-TRC20 и USDC-TRC20)
```

**Ключевой инвариант**: для одного пользователя `userIndex` одинаков во всех сетях. Это даёт детерминированную связку `user_id ↔ index ↔ адрес` в любой сети.

**Адрес = сеть, не токен.** На одном ETH-адресе принимаются и USDT и USDC. То же на Tron. Поэтому таблица `crypto_addresses` хранит пары `(user, network)`, а не `(user, network, token)`.

### 2.2 Поток данных

```
┌───────────────────────────────────────────────────────────────┐
│                     Backend (Spring Boot)                     │
│                                                               │
│  ┌──────────────┐                                             │
│  │ Master Seed  │  ← из ENV / KMS, никогда не пишется в БД    │
│  └──────┬───────┘                                             │
│         │ derive                                              │
│         ▼                                                     │
│  ┌──────────────────┐    ┌────────────────────────────────┐   │
│  │ AddressGenerator │───▶│ crypto_addresses (БД)          │   │
│  └──────────────────┘    │ user_id | network | address    │   │
│                          │ derivation_index | path        │   │
│                          └────────────┬───────────────────┘   │
│                                       │                       │
│  ┌──────────────────┐                 │ lookup by address     │
│  │ DepositMonitor   │◀────────────────┘                       │
│  │ (ETH: web3j      │                                         │
│  │  TRX: TronGrid)  │  detect Transfer events                 │
│  └────────┬─────────┘                                         │
│           │ запись в crypto_deposits                          │
│           ▼                                                   │
│  ┌─────────────────────────────────────────────────────────┐  │
│  │ Internal Ledger:                                        │  │
│  │   user_balances  — баланс в USD                         │  │
│  │   balance_transactions — лог всех движений              │  │
│  └────────────────────────┬────────────────────────────────┘  │
│                           │                                   │
│  ┌────────────────────────▼────────────────────────────────┐  │
│  │ SweepService — переводит депозит с user_address на      │  │
│  │ hot_wallet (защита: не держим деньги размазанными)      │  │
│  └─────────────────────────────────────────────────────────┘  │
│                                                               │
│  ┌─────────────────────────────────────────────────────────┐  │
│  │ WithdrawalService:                                      │  │
│  │   user → request → PENDING                              │  │
│  │   admin/rules → approve → отправка из hot_wallet        │  │
│  └─────────────────────────────────────────────────────────┘  │
└───────────────────────────────────────────────────────────────┘
```

---

## 3. Терминология

| Термин | Описание |
|---|---|
| **BIP39** | Стандарт: 12/24 английских слова, кодирующих 128/256 бит энтропии (seed). |
| **BIP32** | Стандарт деривации иерархии ключей из seed. |
| **BIP44** | Стандарт путей деривации: `m/purpose'/coin_type'/account'/change/index`. Для ETH coin_type=60, для TRX=195. |
| **HD wallet** | Hierarchical Deterministic — из одного seed получаем дерево ключей детерминированно. |
| **Hot wallet** | Кошелёк, чьи ключи доступны бекенду для отправки транзакций (для выводов). |
| **Cold wallet** | Кошелёк, чей ключ хранится оффлайн (для холодного резерва капитала). |
| **Sweep** | Перевод средств с пользовательского адреса на hot wallet. Не оставляем деньги размазанными по 10000 адресам. |
| **Confirmations** | Сколько блоков подтвердили транзакцию. ETH: 12, TRX: 20. |
| **Custodial** | Платформа держит приватные ключи. Пользователь имеет только запись о балансе. |
| **ERC-20 / TRC-20** | Стандарты токенов на Ethereum / Tron соответственно. |

---

## 4. Структура файлов

Модуль интегрирован в существующую плоскую структуру `com.playchess2earn.chess.*`. Все файлы префиксированы `Crypto*` для группировки.

```
playchess2earn-back/
└── src/main/
    ├── kotlin/com/playchess2earn/chess/
    │   ├── ChessApplication.kt          ← регистрация CryptoProperties
    │   ├── configuration/
    │   │   └── Web3Config.kt            ← бины Web3j, RestClient
    │   ├── props/
    │   │   └── CryptoProperties.kt      ← вся крипто-конфигурация
    │   ├── enums/
    │   │   ├── CryptoNetwork.kt
    │   │   ├── CryptoToken.kt
    │   │   ├── CryptoDepositStatus.kt
    │   │   ├── CryptoWithdrawalStatus.kt
    │   │   └── BalanceTxType.kt
    │   ├── entity/
    │   │   ├── CryptoAddress.kt
    │   │   ├── CryptoDeposit.kt
    │   │   ├── CryptoWithdrawal.kt
    │   │   ├── UserBalance.kt
    │   │   └── BalanceTransaction.kt
    │   ├── repository/
    │   │   └── Crypto*Repository.kt + UserBalanceRepository + BalanceTransactionRepository
    │   ├── service/
    │   │   ├── CryptoMasterSeedService.kt        (этап 1)
    │   │   ├── CryptoAddressService.kt           (этап 1)
    │   │   ├── CryptoEthAddressGenerator.kt      (этап 1)
    │   │   ├── CryptoTrxAddressGenerator.kt      (этап 1)
    │   │   ├── CryptoEthDepositMonitor.kt        (этап 2)
    │   │   ├── CryptoTrxDepositMonitor.kt        (этап 2)
    │   │   ├── CryptoBalanceService.kt           (этап 2)
    │   │   ├── CryptoSweepService.kt             (этап 3)
    │   │   ├── CryptoWithdrawalService.kt        (этап 4)
    │   │   ├── MoneyService.kt                   ← НЕ переименовывать (используется игровой логикой)
    │   │   └── impl/
    │   │       └── Crypto*ServiceImpl.kt
    │   ├── controller/
    │   │   ├── CryptoWalletController.kt         (этап 1)
    │   │   └── CryptoAdminController.kt          (этап 4)
    │   └── schedulers/
    │       ├── CryptoDepositMonitorScheduler.kt  (этап 2)
    │       └── CryptoSweepScheduler.kt           (этап 3)
    └── resources/
        └── application.yml                       ← блок `crypto:`
```

---

## 5. Этапы работы

### Этап 0 — Фундамент ✅ ГОТОВО

**Цель**: подключить зависимости, описать конфигурацию, создать энумы, сущности БД и репозитории. Без бизнес-логики — только структура.

#### 5.0.1 Зависимости

Файл: [`build.gradle.kts`](../build.gradle.kts)

Добавлено:

```kotlin
// --- Crypto / Blockchain ---
implementation("org.web3j:core:4.12.0")
implementation("org.web3j:contracts:4.12.0")
```

**Почему web3j**: основная JVM-библиотека для Ethereum. Внутри содержит:
- BIP39 (mnemonic ↔ seed)
- BIP32 (HD-ключи)
- ECC (secp256k1) — та же кривая используется и в Tron, поэтому одна библиотека покрывает обе сети
- Подпись транзакций, ABI-кодирование, обёртки ERC-20 контрактов

**Tron SDK** добавим на этапе 3 (отправка sweep-транзакций и выводов в Tron). Для генерации адресов и polling-мониторинга через TronGrid HTTP API хватает web3j + RestClient.

#### 5.0.2 Конфигурация

Файл: [`props/CryptoProperties.kt`](../src/main/kotlin/com/playchess2earn/chess/props/CryptoProperties.kt)

`@ConfigurationProperties(prefix = "crypto")` — типизированная конфигурация. Структура:

```
crypto:
  master-mnemonic            ← BIP39 фраза (24 слова), из ENV
  mnemonic-passphrase        ← опциональная BIP39 passphrase
  networks:
    eth:
      rpc-url                ← Alchemy / своя нода
      chain-id               ← 1 (mainnet)
      confirmations-required ← 12
      hot-wallet-address     ← адрес, на который идёт sweep
      poll-interval-seconds  ← как часто опрашиваем блокчейн
      sweep-threshold-usd    ← минимум для sweep (защита от микро-балансов)
      tokens:
        usdt: { contract-address, decimals }
        usdc: { contract-address, decimals }
    trx:
      api-url                ← https://api.trongrid.io
      api-key                ← TronGrid API key (опционально)
      ... (аналогично)
  withdrawal:
    auto-approve-threshold-usd ← 0 = ручное одобрение всех выводов
    daily-limit-usd
```

Файл: [`resources/application.yml`](../src/main/resources/application.yml)

Дефолтные значения для dev:
- `master-mnemonic` = тестовая фраза `test test test test test test test test test test test junk` (стандартная testseed Ethereum dev — НЕ ИСПОЛЬЗОВАТЬ В ПРОДЕ).
- USDT-ERC20 контракт: `0xdAC17F958D2ee523a2206206994597C13D831ec7` (mainnet)
- USDC-ERC20 контракт: `0xA0b86991c6218b36c1d19D4a2e9Eb0cE3606eB48` (mainnet)
- USDT-TRC20 контракт: `TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t` (mainnet)
- USDC-TRC20 контракт: `TEkxiTehnzSmSe2XqrBj4w32RUN966rdz8` (mainnet)

Файл: [`ChessApplication.kt`](../src/main/kotlin/com/playchess2earn/chess/ChessApplication.kt)

`CryptoProperties::class` добавлен в `@EnableConfigurationProperties` — без этого Spring не подхватит конфиг.

#### 5.0.3 Бины блокчейн-клиентов

Файл: [`configuration/Web3Config.kt`](../src/main/kotlin/com/playchess2earn/chess/configuration/Web3Config.kt)

Создаёт два бина:

1. **`ethWeb3j: Web3j`** — клиент для JSON-RPC к Ethereum-ноде. Используется во всех ETH-операциях: чтение блоков, баланса, отправка транзакций.

2. **`trxRestClient: RestClient`** — Spring 6 HTTP-клиент для TronGrid REST API. `TRON-PRO-API-KEY` подставляется автоматически, если задан в конфиге (повышает rate limit).

#### 5.0.4 Энумы

| Файл | Значения | Особенности |
|---|---|---|
| [`CryptoNetwork.kt`](../src/main/kotlin/com/playchess2earn/chess/enums/CryptoNetwork.kt) | `ETH(60)`, `TRX(195)` | Поле `bip44CoinType` — параметр для BIP44 пути деривации. |
| [`CryptoToken.kt`](../src/main/kotlin/com/playchess2earn/chess/enums/CryptoToken.kt) | `USDT`, `USDC` | Простой энум. Префикс `Crypto`, чтобы не конфликтовать с существующей entity `Token` (refresh-токен). |
| [`CryptoDepositStatus.kt`](../src/main/kotlin/com/playchess2earn/chess/enums/CryptoDepositStatus.kt) | `DETECTED → CONFIRMED → CREDITED → SWEEPING → SWEPT` (+ `FAILED`) | Жизненный цикл крипто-депозита. |
| [`CryptoWithdrawalStatus.kt`](../src/main/kotlin/com/playchess2earn/chess/enums/CryptoWithdrawalStatus.kt) | `REQUESTED → APPROVED → PROCESSING → COMPLETED` (+ `REJECTED`, `FAILED`) | Жизненный цикл вывода. |
| [`BalanceTxType.kt`](../src/main/kotlin/com/playchess2earn/chess/enums/BalanceTxType.kt) | `CRYPTO_DEPOSIT`, `CRYPTO_WITHDRAWAL`, `FIAT_DEPOSIT`, `FIAT_WITHDRAWAL`, `GAME_RESERVE`, `GAME_RESERVE_RELEASE`, `GAME_WIN`, `GAME_LOSS`, `COMMISSION`, `ADJUSTMENT` | **Общий** энум для логирования всех движений баланса. Покрывает крипту, фиат, игровые операции, ручные корректировки. |

#### 5.0.5 Сущности БД

Все наследуют [`AbstractEntity`](../src/main/kotlin/com/playchess2earn/chess/entity/AbstractEntity.kt) (поля `createdAt`, `updatedAt` через Hibernate `@CreationTimestamp` / `@UpdateTimestamp`).

##### `CryptoAddress` — [файл](../src/main/kotlin/com/playchess2earn/chess/entity/CryptoAddress.kt)

Адрес пользователя в конкретной сети. Один адрес — все токены этой сети (USDT + USDC на одном ETH-адресе).

Уникальность:
- `(user_id, network)` — у пользователя один адрес на сеть.
- `(network, address)` — адрес не повторяется в пределах сети (защита от коллизий деривации).

Поля:
- `derivationIndex: Long` — индекс пользователя в HD-дереве (одинаковый для всех сетей этого user).
- `derivationPath: String` — фактический путь типа `m/44'/60'/0'/0/42` (хранится для аудита).
- `isActive: Boolean` — флаг, чтобы при ротации можно было пометить адрес как старый.

##### `CryptoDeposit` — [файл](../src/main/kotlin/com/playchess2earn/chess/entity/CryptoDeposit.kt)

Лог входящих транзакций. Создаётся монитором при обнаружении Transfer-события.

Уникальность: `(network, tx_hash, log_index)` — защита от двойного обработки одного события (в одной транзакции может быть несколько Transfer-логов).

Ключевые поля:
- `amount` (precision 36, scale 18) — точное количество токена.
- `amountUsd` (precision 18, scale 4) — зафиксированный USD-эквивалент на момент депозита.
- `status` — этап обработки (от `DETECTED` до `SWEPT`).
- `confirmations` — текущее количество подтверждений (обновляется до confirmed_at).
- `sweepTxHash` — хеш транзакции вывода на hot wallet (заполняется в `SweepService`).

##### `CryptoWithdrawal` — [файл](../src/main/kotlin/com/playchess2earn/chess/entity/CryptoWithdrawal.kt)

Запрос пользователя на вывод. Создаётся в `REQUESTED`, дальше идёт через approve.

Ключевые поля:
- `toAddress: String` — куда отправляем (внешний адрес).
- `approvedBy: Long?` — id админа, который одобрил.
- `rejectionReason: String?` — текст отказа.
- `networkFee: BigDecimal?` — реальная сетевая комиссия после выполнения tx.

##### `UserBalance` — [файл](../src/main/kotlin/com/playchess2earn/chess/entity/UserBalance.kt)

Внутренний баланс пользователя в USD (агрегат). Не привязан к источнику средств — крипта это или фиат.

- `availableAmount` — доступно для использования (игр, выводов).
- `pendingAmount` — зарезервировано (под текущий вывод или ставку).
- `@Version` — optimistic locking. Защита от race condition при параллельных списаниях.
- Уникальность `(user_id, currency)` — на пользователя один баланс на валюту (пока только USD).

##### `BalanceTransaction` — [файл](../src/main/kotlin/com/playchess2earn/chess/entity/BalanceTransaction.kt)

Единый журнал всех движений баланса. Каждая операция (депозит, вывод, выигрыш, проигрыш, комиссия) создаёт запись.

- `amount: BigDecimal` — знаковая сумма (+ или −).
- `balanceAfter: BigDecimal` — баланс после операции (для аудита, чтобы быстро восстановить историю).
- `referenceType` + `referenceId` — полиморфная ссылка на источник (например, `"CryptoDeposit"` + id депозита).

#### 5.0.6 Репозитории

Стандартный паттерн `CrudRepository<Entity, Long>` Spring Data JPA. Каждый репозиторий объявляет специфичные методы поиска:

- [`CryptoAddressRepository`](../src/main/kotlin/com/playchess2earn/chess/repository/CryptoAddressRepository.kt) — `findByUserAndNetwork`, `findByNetworkAndAddress` (lookup при депозите).
- [`CryptoDepositRepository`](../src/main/kotlin/com/playchess2earn/chess/repository/CryptoDepositRepository.kt) — `findByNetworkAndTxHashAndLogIndex` (idempotency), `findAllByStatus` (для воркеров).
- [`CryptoWithdrawalRepository`](../src/main/kotlin/com/playchess2earn/chess/repository/CryptoWithdrawalRepository.kt) — поиск pending заявок, история по пользователю.
- [`UserBalanceRepository`](../src/main/kotlin/com/playchess2earn/chess/repository/UserBalanceRepository.kt) — `findByUserAndCurrency` (главный lookup).
- [`BalanceTransactionRepository`](../src/main/kotlin/com/playchess2earn/chess/repository/BalanceTransactionRepository.kt) — история движений по пользователю.

#### 5.0.7 Архитектурные решения этого этапа

| Решение | Обоснование |
|---|---|
| Адрес = `(user, network)` без `token` | На EVM/Tron один адрес принимает все токены сети. Раздельные таблицы привели бы к дублированию. |
| Баланс в **одной** внутренней валюте (USD) | Упрощает игровую логику (ставки), курс крипты к USD фиксируем на момент депозита. |
| `BalanceTransaction` — общий журнал для крипты и фиата | Будущие фиатные шлюзы (этап после крипты) ложатся в эту же структуру. |
| `MoneyService` НЕ переименовываем | Используется в `GameServiceImpl` / `LobbyServiceImpl`. Это игровой фасад над балансом — он останется, но внутри будет читать `UserBalance`. |
| Префикс `Crypto*` во всех именах | Сохраняет плоскую структуру пакетов проекта и избегает конфликтов имён (`Token` уже есть). |
| Hibernate `ddl-auto: update` | Унаследовано от проекта. Для прода нужен Flyway (TODO). |

#### 5.0.8 Открытые вопросы / TODO

- [ ] **Flyway-миграции** — сейчас Hibernate `update`, для прода это рискованно (не контролирует историю изменений схемы).
- [ ] **Установка JDK 21 локально** — у владельца репозитория нет Java, поэтому компиляция этапа 0 не проверена локально. Проверка отложена до Docker-сборки или установки SDKMAN.
- [ ] **Хранение мастер-фразы** — в проде нужен KMS (AWS / GCP Secret Manager / Vault). Сейчас читается из ENV.
- [ ] **Двойная защита от race** на балансе — `@Version` есть, но также нужен `SELECT ... FOR UPDATE` в критических местах.

---

### Этап 1 — Генерация адресов ✅ ГОТОВО

**Цель**: пользователь может запросить адрес для пополнения. Адрес деривируется детерминированно из мастер-фразы по стандарту BIP44, сохраняется в БД, повторный запрос возвращает тот же адрес.

#### 5.1.1 Поток для пользователя

```
1. User → GET /wallet/deposit-address?network=ETH
2. CryptoWalletController берёт текущего user из JWT
3. CryptoAddressService.getOrCreate(user, ETH)
       │
       ├── Если есть в crypto_addresses → возвращает
       │
       └── Иначе:
           ├── CryptoMasterSeedService.deriveKey(ETH, user.id)
           │      → Bip32ECKeyPair (приватный + публичный ключ)
           ├── CryptoEthAddressGenerator.generate(user.id)
           │      → "0xAbC...Def" + path "m/44'/60'/0'/0/42"
           ├── save CryptoAddress в БД
           └── вернуть
4. Возвращаем DTO { network, address, supportedTokens, confirmationsRequired }
```

#### 5.1.2 Файлы и их роли

##### Утилита: [`util/CryptoBase58.kt`](../src/main/kotlin/com/playchess2earn/chess/util/CryptoBase58.kt)

Чистый Base58 + Base58Check кодировщик. Используется при формировании Tron-адресов. Без зависимостей (намеренно не тянем bitcoinj ради одной функции).

Поддерживает:
- `encode(bytes)` — Base58 без чексумы.
- `encodeChecked(payload)` — Base58Check: добавляет 4-байтную SHA256(SHA256())-чексуму перед кодированием. Это стандарт Bitcoin/Tron.

##### Master Seed: [`service/CryptoMasterSeedService.kt`](../src/main/kotlin/com/playchess2earn/chess/service/CryptoMasterSeedService.kt) + [`impl/CryptoMasterSeedServiceImpl.kt`](../src/main/kotlin/com/playchess2earn/chess/service/impl/CryptoMasterSeedServiceImpl.kt)

Единственный сервис, владеющий мастер HD-ключом. Наружу выдаёт только производные ключи через `deriveKey(network, index)`.

**Что происходит на старте**:
1. Берём mnemonic из `CryptoProperties.masterMnemonic` (ENV).
2. Валидируем (12/15/18/21/24 слова + BIP39 контрольная сумма).
3. `MnemonicUtils.generateSeed(mnemonic, passphrase)` → 64-байтный seed (PBKDF2-HMAC-SHA512, 2048 раундов — это и есть BIP39).
4. `Bip32ECKeyPair.generateKeyPair(seed)` → master ключ.

Если что-то не так — приложение **падает на старте**, а не при первом депозите. Это важно: ошибки конфига должны обнаруживаться при boot, а не в run-time.

**Метод `deriveKey`**:
- Путь: `m / 44' / {coin_type}' / 0' / 0 / {index}`.
- Первые 3 уровня — hardened (требуют приватный ключ родителя, защищены).
- Последние 2 — non-hardened.
- `index` ограничен диапазоном `[0, 2^31)`.
- Метод чистый (без побочных эффектов), потокобезопасен без синхронизации.

##### Стратегия генерации: [`service/CryptoAddressGenerator.kt`](../src/main/kotlin/com/playchess2earn/chess/service/CryptoAddressGenerator.kt)

Общий интерфейс с двумя реализациями. Spring собирает их в `List<CryptoAddressGenerator>`, `CryptoAddressService` строит карту `network → generator` для O(1)-выбора.

**ETH**: [`impl/CryptoEthAddressGeneratorImpl.kt`](../src/main/kotlin/com/playchess2earn/chess/service/impl/CryptoEthAddressGeneratorImpl.kt)

Алгоритм формирования Ethereum-адреса:
1. `Bip32ECKeyPair` от MasterSeedService для пути `m/44'/60'/0'/0/n`.
2. `Keys.getAddress(publicKey)` — web3j считает `keccak256(uncompressed_pubkey)[-20:]` → 40 hex-символов.
3. `Keys.toChecksumAddress("0x" + hex)` — применяем EIP-55 регистр (некоторые буквы становятся заглавными по правилу — это защита от опечаток).

Этот адрес работает для всех EVM-сетей (ETH, BSC, Polygon, Arbitrum, Optimism) — если добавим их, генератор переиспользуется.

**TRX**: [`impl/CryptoTrxAddressGeneratorImpl.kt`](../src/main/kotlin/com/playchess2earn/chess/service/impl/CryptoTrxAddressGeneratorImpl.kt)

Алгоритм формирования Tron-адреса:
1. `Bip32ECKeyPair` для пути `m/44'/195'/0'/0/n` (Tron использует ту же secp256k1, что и Ethereum).
2. Считаем тот же 20-байтный raw-адрес, что в Ethereum (последние 20 байт keccak256 от публичного ключа).
3. Префиксуем байтом `0x41` (Tron mainnet) → 21 байт payload.
4. `CryptoBase58.encodeChecked(payload)` → Base58 от `payload + sha256(sha256(payload))[:4]` → 34 символа, начинается с 'T'.

Mainnet/testnet отличаются префиксным байтом (0x41 vs 0xa0). Сейчас зашит mainnet.

##### Фасад: [`service/CryptoAddressService.kt`](../src/main/kotlin/com/playchess2earn/chess/service/CryptoAddressService.kt) + [`impl/CryptoAddressServiceImpl.kt`](../src/main/kotlin/com/playchess2earn/chess/service/impl/CryptoAddressServiceImpl.kt)

API для всего остального кода. Три метода:
- `getOrCreate(user, network)` — основной. Идемпотентный: повторный вызов вернёт тот же адрес.
- `getUserAddresses(user)` — все адреса пользователя.
- `findByAddress(network, address)` — обратный поиск (используется мониторами депозитов на Этапе 2).

Ключевые гарантии impl:
- **Индекс деривации = `User.id`** — детерминированно, уникально, помещается в BIP32 диапазон.
- **Race-safe**: при двух одновременных запросах одного и того же `(user, network)` оба генерируют идентичный адрес, но БД-уникальность ловит дубль; проигравший фетчит существующий и возвращает.
- **Network enabled check**: если сеть выключена в конфиге — `IllegalArgumentException`, до деривации не доходим.

##### DTO: [`dto/CryptoDepositAddressDto.kt`](../src/main/kotlin/com/playchess2earn/chess/dto/CryptoDepositAddressDto.kt)

Ответ контроллера. Содержит:
- `network`, `address` — основное.
- `supportedTokens` — список токенов, которые принимаются по этому адресу (`[USDT, USDC]`). Берётся из конфига сети.
- `confirmationsRequired` — для UI: показать "ждём 12 подтверждений".

##### Контроллер: [`controller/CryptoWalletController.kt`](../src/main/kotlin/com/playchess2earn/chess/controller/CryptoWalletController.kt)

Два endpoint-а, оба требуют авторизации:

| Method | Path | Описание |
|---|---|---|
| GET | `/wallet/deposit-address?network=ETH` | Получить адрес для конкретной сети (создаст, если ещё нет). |
| GET | `/wallet/deposit-addresses` | Список всех уже выданных адресов пользователя. |

Текущий пользователь определяется через `Authentication` из Spring Security (тот же паттерн, что в `UserController`).

#### 5.1.3 Архитектурные решения

| Решение | Обоснование |
|---|---|
| Master-ключ в private field, не выдаётся наружу | Минимизация поверхности атаки. Никакой код не может его залогировать. |
| `User.id` как `derivation_index` | Простота, детерминизм, уникальность. Альтернатива — отдельный counter — добавляет место для багов без выгоды. |
| Адрес деривируется лениво (при первом запросе) | Не засоряем БД миллиардом неиспользуемых адресов. |
| Общий интерфейс `CryptoAddressGenerator` + Spring `List<...>` injection | Easy расширение: новая сеть = новый `@Service` impl, ничего больше менять не нужно. |
| `Base58` написан в проекте | Tron-специфика, для одной утилитной функции не тянем bitcoinj (2+ MB зависимостей). |
| Race protection через DB unique constraint + retry | Чем мьютекс — лучше БД-уникальность: работает между инстансами приложения, не только потоками. |

#### 5.1.4 Тестирование вручную

После старта приложения с переменными окружения:

```bash
export CRYPTO_MASTER_MNEMONIC="<твоя 24-словная фраза>"
export ETH_RPC_URL="https://eth-mainnet.g.alchemy.com/v2/<key>"

curl -X GET 'http://localhost:9001/wallet/deposit-address?network=ETH' \
  -H "Authorization: Bearer <jwt>"
# → { "network": "ETH", "address": "0x...", "supportedTokens": ["USDT","USDC"], "confirmationsRequired": 12 }

curl -X GET 'http://localhost:9001/wallet/deposit-address?network=TRX' \
  -H "Authorization: Bearer <jwt>"
# → { "network": "TRX", "address": "T...", "supportedTokens": ["USDT","USDC"], "confirmationsRequired": 20 }
```

Адреса детерминированны: одна и та же mnemonic + один и тот же user.id → всегда один и тот же адрес.

#### 5.1.5 Открытые вопросы / TODO

- [ ] **Unit-тесты на генераторы** — проверить, что для известного тестового mnemonic мы получаем ожидаемые адреса (есть стандартные test vectors для BIP39/BIP44/Tron).
- [ ] **KMS интеграция** — сейчас mnemonic в ENV, в проде нужен AWS KMS / Vault / GCP Secret Manager (см. раздел 6).
- [ ] **Ограничение на количество поддерживаемых сетей в одном вызове** — пока пользователь может запросить только одну сеть за раз. UI решит, нужен ли batch endpoint.
- [ ] **Префикс `/api`** — в проекте контроллеры без `/api`. Если когда-то добавят prefix — пути крипты должны это унаследовать.

---

### Этап 2 — Мониторинг депозитов ✅ ГОТОВО

**Цель**: автоматически обнаруживать входящие переводы на наши адреса в Ethereum и Tron, ждать N подтверждений, после чего зачислять USD-эквивалент на `UserBalance`.

#### 5.2.1 Жизненный цикл депозита

```
[ничего] ──monitor─→ DETECTED ──confirmations≥N─→ CONFIRMED ──balanceService─→ CREDITED
                        │           │                    │
                        │           ▼                    ▼
                        │   confirmations растут     UserBalance += amountUsd
                        │   каждый тик              + запись в BalanceTransaction
                        │
                        └─ если реорг блокчейна или ошибка → FAILED (терминальное)
```

После `CREDITED` депозит ждёт Этапа 3 — `SweepService` переведёт средства с пользовательского адреса на hot wallet (`SWEEPING` → `SWEPT`).

#### 5.2.2 Подходы по сетям

| Аспект | Ethereum | Tron |
|---|---|---|
| Клиент | web3j (JSON-RPC) | Spring `RestClient` (REST TronGrid) |
| Получение блока | `eth_blockNumber` | `POST /wallet/getnowblock` |
| Получение событий | `eth_getLogs` с фильтром по контракту + Transfer topic | `GET /v1/contracts/{contract}/events?event_name=Transfer&min_block_timestamp=...` |
| Фильтрация диапазона | Точно по блокам (RPC возвращает только запрошенный диапазон) | По времени + клиентский фильтр по `block_number` (TronGrid не умеет точно по блокам) |
| Адрес в событии | `topic[2]` — 32-байтный с padding, последние 40 hex = адрес | `result["to"]` — hex с префиксом "41" или Base58 (если `visible=true`) |
| Pagination | Не нужна (одного запроса хватает) | Через `meta.links.next` (TronGrid пагинирует по 200) |
| Confirmations | 12 (по умолчанию) | 20 (по умолчанию) |
| Polling | 30 секунд | 15 секунд (Tron делает блоки быстрее) |

#### 5.2.3 Файлы и их роли

##### Sync state: [`entity/CryptoSyncState.kt`](../src/main/kotlin/com/playchess2earn/chess/entity/CryptoSyncState.kt) + [repo](../src/main/kotlin/com/playchess2earn/chess/repository/CryptoSyncStateRepository.kt)

Одна строка на сеть, хранит `lastProcessedBlock`. Это точка возобновления: после рестарта мы знаем, откуда продолжать сканировать. Без этого:
- либо сканируем весь блокчейн (миллионы блоков, дорого);
- либо теряем события за время downtime.

При первом запуске монитор инициализирует state текущим блоком — мы НЕ обрабатываем историю до старта приложения (это сознательное решение: если деплоим новый проект, никаких старых депозитов не существует; если миграция — отдельный backfill через ручной script).

##### Конвертация курса: [`service/CryptoPriceService.kt`](../src/main/kotlin/com/playchess2earn/chess/service/CryptoPriceService.kt) + [impl](../src/main/kotlin/com/playchess2earn/chess/service/impl/CryptoPriceServiceImpl.kt)

Минимально простая реализация: USDT/USDC = 1:1 USD. Курс фиксируется в `CryptoDeposit.amountUsd` в момент детекции и больше никогда не пересчитывается (важно: если бы был волатильный токен — иначе пользователь получил бы один баланс, а потом курс изменился бы).

**TODO**: при добавлении ETH/TRX/BTC как платёжных активов — нужен `CoinGeckoCryptoPriceService` с кешем 60s.

##### Баланс: [`service/CryptoBalanceService.kt`](../src/main/kotlin/com/playchess2earn/chess/service/CryptoBalanceService.kt) + [impl](../src/main/kotlin/com/playchess2earn/chess/service/impl/CryptoBalanceServiceImpl.kt)

Три метода:
- `getOrCreate(user, "USD")` — гарантирует наличие `UserBalance` строки. Race-safe через unique constraint + retry.
- `find(user, "USD")` — readonly.
- `creditDeposit(deposit)` — **атомарная** операция: проверяет статус (идемпотентно отшивает уже зачисленный), считает `availableAmount += amountUsd`, создаёт строку в `BalanceTransaction`, переводит депозит в `CREDITED`.

Защита от двойного крединга — три уровня:
1. Idempotent check в начале метода (если уже `CREDITED/SWEEPING/SWEPT` — return без изменений).
2. `@Transactional` на методе — либо всё, либо ничего.
3. `@Version` на `UserBalance` — optimistic locking, конкурентные обновления откатываются.

##### Monitor interface: [`service/CryptoDepositMonitor.kt`](../src/main/kotlin/com/playchess2earn/chess/service/CryptoDepositMonitor.kt)

Простой интерфейс: `network` + `tick()`. Каждый цикл:
1. Узнаёт текущий блок.
2. Сканирует новые блоки на наши адреса (создаёт `DETECTED`).
3. Обновляет confirmations, переводит достигнувших порога в `CONFIRMED`.
4. Зачисляет CONFIRMED через `CryptoBalanceService.creditDeposit` → `CREDITED`.

Конструктивно — отдельный метод `tick()`, который ловит исключения внутри. Один сбой не прерывает scheduler.

##### ETH monitor: [`impl/CryptoEthDepositMonitorImpl.kt`](../src/main/kotlin/com/playchess2earn/chess/service/impl/CryptoEthDepositMonitorImpl.kt)

Ключевые моменты:
- `TRANSFER_EVENT_SIGNATURE` вычисляется через `EventEncoder.encode(Event("Transfer", ...))` — никаких хардкод-magic-строк.
- Загружаем все наши ETH-адреса в `Map<lowercased_address, CryptoAddress>` в начале цикла — O(1) lookup на каждое событие.
- `MAX_BLOCK_RANGE = 500` — лимит блоков на один `eth_getLogs` (Alchemy/Infura free tiers режут запросы свыше ~500-1000 блоков).
- Если отстаём от блокчейна — догоним за несколько тиков (берём `min(currentBlock, lastBlock + MAX_BLOCK_RANGE)`).
- При коллизии insert (двойной запуск или одинаковый event) — `DataIntegrityViolationException` ловится, продолжаем.

##### TRX monitor: [`impl/CryptoTrxDepositMonitorImpl.kt`](../src/main/kotlin/com/playchess2earn/chess/service/impl/CryptoTrxDepositMonitorImpl.kt)

Сложнее, чем ETH-монитор по нескольким причинам:

1. **TronGrid API даёт события только по времени, не по блокам.** Берём с буфером: `min_block_timestamp = now - (pollInterval + 30s)`, клиентски фильтруем по `block_number > lastProcessedBlock`.

2. **Формат адресов**. TronGrid возвращает адреса в hex-формате с префиксом "41" (42 символа). Наши адреса в БД в Base58 (формат "T..."). При старте цикла строим карту `hex41 → CryptoAddress` через `CryptoBase58.decodeChecked(...)`.

3. **Pagination**. TronGrid пагинирует ответы (200 событий на страницу), даёт `meta.links.next` с fingerprint. Парсим fingerprint, идём по страницам до конца или пока не упрёмся в `MAX_PAGES_PER_TOKEN = 10` (защита от бесконечного цикла).

4. **Поддержка обоих форматов адресов** в `result.to` (hex с/без префикса, Base58) через `normalizeTronHexAddress` — TronGrid в разных эндпоинтах ведёт себя неконсистентно.

##### Утилита Base58 — расширена: [`util/CryptoBase58.kt`](../src/main/kotlin/com/playchess2earn/chess/util/CryptoBase58.kt)

Добавлены:
- `decode(input)` — обратное декодирование Base58 → bytes.
- `decodeChecked(input)` — Base58Check с проверкой 4-байтной чексумы (бросает `IllegalArgumentException` при мисматче).

Используется TRX-монитором для конвертации наших адресов Base58 → hex41 для сравнения с TronGrid-форматом.

##### Scheduler: [`schedulers/CryptoDepositMonitorScheduler.kt`](../src/main/kotlin/com/playchess2earn/chess/schedulers/CryptoDepositMonitorScheduler.kt)

Два метода с `@Scheduled(fixedDelayString = ...)`. `fixedDelay` (не `fixedRate`) — следующий запуск через N мс **после** окончания предыдущего. Это исключает накладывание (overlap), если RPC тормозит.

SpEL `#{${...} * 1000}` конвертирует секунды из конфига в миллисекунды для аннотации.

#### 5.2.4 Архитектурные решения

| Решение | Обоснование |
|---|---|
| Сохраняем USD-эквивалент на момент детекции (`amountUsd`) | Если когда-то добавим волатильный токен — пользователь зачисляется по курсу depositа, а не по текущему. Аудиторский след. |
| Адреса в памяти при каждом тике (load + Map) | Простота. При 1000 пользователей это 1000 строк × 50 байт = 50 КБ — не проблема. При 100к+ — TODO: перейти на Redis кеш. |
| Idempotency через unique constraint `(network, tx_hash, log_index)` | Хорошо известный паттерн; работает между перезапусками приложения и между несколькими инстансами. |
| Двухфазный transition (DETECTED → CONFIRMED → CREDITED) | Видимость для оператора в любой момент времени. CONFIRMED, но не CREDITED — индикатор проблемы со зачислением. |
| `creditDeposit` идемпотентный | Защита от двойного крединга при retry. Проверяет статус депозита, отшивает уже credit-нутые. |
| Per-network scheduler (не общий) | Разные интервалы (30s/15s). И падение одной сети не блокирует другую. |
| `fixedDelay`, не `fixedRate` | Гарантия отсутствия overlap, если tick займёт больше pollIntervalSeconds. |

#### 5.2.5 Открытые вопросы / TODO

- [ ] **Backfill script** — если запускаемся на сети, где уже есть наши адреса с историей депозитов (миграция с другого провайдера), нужно сканировать прошлые блоки. Сейчас стартуем с текущего блока.
- [ ] **Re-org handling** — Ethereum иногда переписывает последние блоки. Сейчас полагаемся на `confirmations >= 12` как защиту. Можно дополнительно проверять `block.hash` на расхождение.
- [ ] **Multi-instance lock** — если запускать несколько копий бекенда, два scheduler-а будут опрашивать параллельно. Сейчас работает за счёт DB-уникальности (повторных INSERT нет), но впустую тратятся RPC-кредиты. Решение — distributed lock (Redis lease).
- [ ] **CoinGecko PriceService** — когда добавим волатильные активы.
- [ ] **Алерты на отставание sync state** — если `lastSyncedAt` давно не обновлялся, что-то сломано. Нужен health-check + метрика.
- [ ] **Кеш адресов** — при росте пользователей вынести `address → CryptoAddress` в Redis с invalidation при создании нового.

---

### Этап 3 — Sweep ⏳

(План.)

---

### Этап 4 — Вывод средств ⏳

(План.)

---

## 6. Безопасность и эксплуатация

### 6.1 Мастер-фраза

- **НИКОГДА** не коммитится в репозиторий.
- В проде — secret manager (KMS / Vault).
- Доступ к серверу с mnemonic = доступ ко всем кошелькам всех пользователей.
- Backup мастер-фразы → надёжный (несколько копий, физически разнесённых, зашифрованных).

### 6.2 Hot wallet vs cold wallet

- **Hot wallet** — адрес, чей приватный ключ доступен бекенду. С него идут выводы.
- **Cold wallet** — отдельный адрес для хранения капитала. Перевод hot → cold делается вручную/по расписанию.
- Правило: на hot wallet держим максимум 2-3x дневного объёма выводов.

### 6.3 Approval flow для выводов

```
auto-approve-threshold-usd = 0    ← ручное одобрение всех (старт)
auto-approve-threshold-usd = 50   ← мелкие выводы автоматически
auto-approve-threshold-usd = 9999 ← фактически всё автоматически
```

### 6.4 Лимиты

- `daily-limit-usd` — суммарный лимит выводов в сутки на пользователя.
- KYC-уровни (будущая фича) могут менять лимит.

---

## 7. История изменений

| Дата | Этап | Что сделано |
|---|---|---|
| 2026-05-14 | 0 | Создан фундамент: зависимости, конфиг, бины, энумы, сущности, репозитории. |
| 2026-05-14 | 1 | Генерация адресов: BIP39/BIP44 деривация, ETH/TRX генераторы, фасад, REST endpoint `/wallet/deposit-address`. |
| 2026-05-14 | 2 | Мониторинг депозитов: sync state, price service, balance service, ETH/TRX мониторы, scheduler. Цикл `DETECTED → CONFIRMED → CREDITED`. |

