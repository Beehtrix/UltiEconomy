# UltiEconomy — Feature Inventory

This document catalogues every operator- or player-visible function, command, content item and
configuration key in this repository, as read directly from source. It is an internal reference
for UAT execution and issue reconciliation — the public description of these features lives on
<https://doc.ultikits.com/>. Update this file in the same pull request as any feature change.

## Conventions

- **ID grammar:** `<repo-slug>.<area>.<action>`, dot-separated, every segment lowercase ASCII
  drawn from `[a-z0-9-]`. `<repo-slug>` is the repository name lowercased with no separators —
  `ultieconomy` here, `ultitools`, `ultichat`, `ultibot`, and `ultitools-example` for
  `UltiTools-External-Example`. `<area>` is the feature section's slug. `<action>` is the verb.
  A `config` row is the one shape that exceeds three segments and is exempt from the
  lowercase-ASCII rule for its key-path suffix:
  `<repo-slug>.config.<file-stem>.<yml key path>`, the key path keeping its own dots and its own
  casing verbatim from the yml file — a config ID is a citation of the key, not a re-derived slug.
  An ID changes only when the feature's identity changes, never on rewording. IDs are unique
  within a repository.
- **Kind**, exactly these eight values: `command`, `config`, `event`, `gui`, `scheduled`,
  `placeholder`, `persistence`, `gate`. Each maps one-to-one onto a reconciliation-table line.
  This module has no `gui` rows (no GUI page class) and, since 6.3.0, no `gate` rows (its one
  `@ConditionalOnConfig` site was removed with UltiKits/UltiEconomy#15). Its two `scheduled` rows
  match the reconciliation table's 2 real `@Scheduled` sites — interest payment and leaderboard
  refresh, both of which had no scheduler at all before this release (UltiEconomy 2.0.0 and earlier).
- **Tier**, exactly three: `player`, `admin`, `internal`. Judged from what the feature is for, not
  from whether it carries a permission string. A feature documented here as currently broken
  keeps the Tier its intended audience would have — brokenness is recorded in the Feature/Manual
  text and the linked issue, not by demoting a row to `internal`.
- **Manual**, exactly three: `detailed`, `brief`, `none`.
- **Target**, exactly four: `player`, `console`, `both`, or `n/a` — the first three read straight
  off `@CmdTarget` for a `command` row (a class or method carrying no `@CmdTarget` at all resolves
  to `both`, confirmed by reading `SenderTypeValidator`'s no-argument constructor in the
  framework); it is a property, not a tier. `n/a` is for every other Kind.
- **Permission:** the literal node string, `none`, or `n/a`. No `@CmdExecutor` in this module sets
  `requireOp = true`, so the `(requireOp=true)` suffix documented in the framework's own
  `FEATURES.md` never appears below.
- **Source:** `ClassName#member` — the class and member that actually reads or applies the
  feature — for every Kind, `config` included.
- **Row order:** by section, then by ID ascending within the section.
- **No manual prose:** no troubleshooting column, no explanatory paragraphs, no draft page text.
  Where a feature's actual runtime behaviour genuinely diverges from what the public doc page or
  this module's own `README.md` describes it as doing, that fact is itself part of "what the
  feature does" and is stated here as a plain, sourced observation, with the filed issue number —
  the same standard the framework's own `FEATURES.md` already applies to its documented `#432`
  defect.

### Reconciliation command family

The canonical form for counting an annotation site across this repository's real sources:

```bash
find <repo-root> -path '*/src/main/java/*' -name '*.java' -not -path '*/target/*' \
  -not -path '*/.worktrees/*' -print0 | xargs -0 grep -nE '^[[:space:]]*@AnnotationName\b' | wc -l
```

**This repository's own trap: a git worktree at `.worktrees/economy-v2/`.** That tree is a
checkout of a different branch, produced by `git worktree add`, not a build artifact — but its
`src/main/java` is a full second copy of this module's source, and a `find` without the
`-not -path '*/.worktrees/*'` exclusion above walks straight into it. Measured directly:

| Instrument | `@CmdMapping` count |
|---|---|
| Canonical form (worktree excluded) | **24** |
| Same command with the `-not -path '*/.worktrees/*'` clause removed | **48** |

Exactly double — `.worktrees/economy-v2` currently mirrors this branch's own source 1:1, so every
site is counted twice. **If a reconciliation line in this document or its companion pull request
ever reports a number at or near 48 rather than 24, the worktree leaked into the count.** Nothing
under `.worktrees/` was read, cited, or counted anywhere in this document.

**Positive control:** the canonical (worktree-excluded) line-start form returns `@CmdExecutor` = 7,
`@CmdMapping` = 24, `@EventListener` = 2 (classes, 2 handler methods total: one each),
`@Scheduled` = 2, `@ConfigEntity` = 1, `@ConditionalOnConfig` = 0, `@ConfigEntry` = 15 (19 before the three `tax.wealth-tax.*` keys and `leaderboard.display-count` were deleted, UltiKits/UltiEconomy#27, UltiKits/UltiEconomy#36), `@Table` = 3 —
confirmed by reading `EcoAdminCommand.java` directly: it alone declares 11 of the 24
`@CmdMapping` sites (`give`, `take`, `set`, `check`, `give <player> <amount> <currency>`,
`take <player> <amount> <currency>`, `set <player> <amount> <currency>`,
`check <player> <currency>`, `treasury`, `treasury withdraw <amount>`,
`treasury withdraw <amount> <currency>`), each confirmed at its own line. This document's own
24 `command`-Kind rows below match that 24 exactly, 1:1 — no bare-`help` short-circuit row exists
here the way the framework's own `/upm help`/`/ulticloud help` do, because every one of this
module's seven `@CmdExecutor` classes overrides `handleHelp` as its own dispatch target and none
of the seven has a `format = "help"`/bare-argument `@CmdMapping` site to begin with.

## Command amounts

Commands check their prerequisites first. With `bank.enabled: false`, `/deposit <amount>`
and `/withdraw <amount>` report `Bank feature is not enabled` in English before parsing the amount.

When a command reaches `<amount>` validation, it parses the decimal before converting it to
the wallet's `double` representation (`CommandAmount#parse`, #99). The decimal value must
survive conversion unchanged. For example, `5.40` and `54e-1` both represent `5.4`, while
`100.000000000000001` would become `100`. The latter returns `Invalid amount` in English
and leaves wallets, notes and treasury balances unchanged.

## Bank

`BankCommand` — class-level `@CmdExecutor(permission = "ultieconomy.bank", alias = {"bank"})`, no
class-level `@CmdTarget` (both mapped methods carry their own method-level
`@CmdTarget(PLAYER)`). Gated at the method body by `EconomyConfig#isBankEnabled` (shipped
default: `true`).

**Fixed (UltiKits/UltiEconomy#14):** the success lines of both rows below used to render
the raw Chinese source text in every language, because the key the source passed had no catalogue
entry. Every key is now an ASCII key present in both catalogues, so the lines follow `language`.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.bank.balance | View the sender's own primary-currency bank balance. Success line: `Your bank balance: <amount>` under `language: en` (UltiKits/UltiEconomy#14) | command | `/bank` | ultieconomy.bank | player | player | brief | BankCommand#onBank |
| ultieconomy.bank.balance-currency | View the sender's bank balance in a named currency; a non-primary currency's own per-currency row. Naming the primary currency (`coins` by default) uses the account wallet the row above shows — the primary currency has one wallet (UltiKits/UltiEconomy#25) | command | `/bank <currency>` | ultieconomy.bank | player | player | brief | BankCommand#onBankCurrency |

## Deposit

For deposits and withdrawals in both primary and named currencies, cash and bank
balances must each change by exactly the parsed amount received by the service.
If either resulting balance would round or overflow in storage, the player sees
`Invalid amount` in English and both balances stay unchanged (#102).

`DepositCommand` — class-level `@CmdExecutor(permission = "ultieconomy.deposit", alias =
{"deposit", "ck"})`. Gated at the method body by `EconomyConfig#isBankEnabled` for the
primary-currency mapping only — `onDepositCurrency` does **not** check `isBankEnabled` at all,
and separately does not check the currency's own `bank-enabled`/`min-deposit` flags either (both
of which `EconomyServiceImpl#depositToBank(uuid, amount, currencyId)` itself enforces one layer
down) — see the `.neg-*` checklist rows for the practical consequence.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.deposit.deposit | Move cash into the primary-currency bank balance, subject to the configured minimum deposit and maximum bank balance. The minimum-deposit reply rounds up to the next cent when needed, while validation uses the exact configured value. Success line: `Successfully deposited <amount> to bank` under `language: en` (UltiKits/UltiEconomy#14) | command | `/deposit <amount>` | ultieconomy.deposit | player | player | brief | DepositCommand#onDeposit |
| ultieconomy.deposit.deposit-currency | Deposit into a named currency's bank balance. For a non-primary currency: that currency's own `bank-enabled`/`min-deposit`/`max-bank-balance`, enforced one call down in `EconomyServiceImpl`, and none of the `bank.enabled` (global) or `bank.min-deposit` (`EconomyConfig`) checks this row's sibling applies. Naming the primary currency deposits into the account wallet under `config/config.yml`'s `bank.enabled`, `bank.min-deposit` and `bank.max-balance` (the primary block of `currencies.yml` is not read for them), refusing with the currency form's generic `Insufficient balance` line rather than the sibling's specific ones (UltiKits/UltiEconomy#25). Success line as `ultieconomy.deposit.deposit` A currency identifier that names no configured currency is refused with `economy.error.currency_not_found` (`Currency not found` under `language: en`) before any balance is read or written, and the identifier is trimmed to its canonical form first (`CurrencyManager#resolve`; UltiKits/UltiEconomy#13, fixed -- earlier versions passed it on unchecked and answered with the generic failure line). | command | `/deposit <amount> <currency>` | ultieconomy.deposit | player | player | brief | DepositCommand#onDepositCurrency |

## Withdraw

`WithdrawCommand` — class-level `@CmdExecutor(permission = "ultieconomy.withdraw", alias =
{"withdraw", "qk"})`. Gated at the method body by `EconomyConfig#isBankEnabled` for the
primary-currency mapping only, the same asymmetry as Deposit above.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.withdraw.withdraw | Move cash out of the primary-currency bank balance back into cash. Success line: `Successfully withdrew <amount> from bank` under `language: en` (UltiKits/UltiEconomy#14) | command | `/withdraw <amount>` | ultieconomy.withdraw | player | player | brief | WithdrawCommand#onWithdraw |
| ultieconomy.withdraw.withdraw-currency | Withdraw from a named currency's bank balance; for a non-primary currency no `bank.enabled` (global) gate applies. Naming the primary currency (`coins` by default) uses the account wallet the row above shows — the primary currency has one wallet — and obeys `config/config.yml`'s `bank.enabled` as the row above does, refusing with the generic `Insufficient balance` line (UltiKits/UltiEconomy#25). Success line as `ultieconomy.withdraw.withdraw` A currency identifier that names no configured currency is refused with `economy.error.currency_not_found` (`Currency not found` under `language: en`) before any balance is read or written, and the identifier is trimmed to its canonical form first (`CurrencyManager#resolve`; UltiKits/UltiEconomy#13, fixed -- earlier versions passed it on unchecked and answered with the generic failure line). | command | `/withdraw <amount> <currency>` | ultieconomy.withdraw | player | player | brief | WithdrawCommand#onWithdrawCurrency |

## Pay

For both primary and named currencies, the full debit and the after-tax credit must each
be exact in the decimal values stored as doubles. If either would round, the sender sees
`Invalid amount` and neither wallet changes (#93).

`PayCommand` — class-level `@CmdExecutor(permission = "ultieconomy.pay", alias = {"pay"})`.
Refuses a zero/negative amount, an offline target, and self-payment; the transfer itself is
atomic across sender-deduct and receiver-credit on the framework's shipped storage backends (see `EconomyServiceImpl#inTransaction` and `ultieconomy.persistence.atomic-transfers`). A failed receiver credit rolls back both wallets. Rounding or overflow reports `Invalid amount`, a storage failure reports `Operation failed`, and exhausting conditional-write retries gives the busy reply. A genuinely unaffordable debit still reports `Insufficient balance` (#45). No compensating refund is issued. Transaction tax is a separate post-wallet write; third-party plugins' separate Vault calls are not one transfer. Unknown commit outcomes retain the documented transaction limits below.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.pay.pay | Transfer primary-currency cash to another online player; the sender's cash always drops by the full requested amount, and the receiver's cash rises by that amount minus the transaction tax (if both `tax.enabled` and `tax.transaction-tax.enabled` are true; otherwise by the full amount). Both the sender's success line and the receiver's notification name the NET amount the receiver was credited, read from the transfer's own receipt (`TransferReceipt#getCredited`; UltiKits/UltiEconomy#18, fixed -- earlier versions quoted the gross amount sent). Under `language: en` the lines read `Successfully transferred <amount> to <target>` and `<sender> transferred <amount> to you` (UltiKits/UltiEconomy#14) | command | `/pay <player> <amount>` | ultieconomy.pay | player | player | brief | PayCommand#onPay, EconomyServiceImpl#transferWithReceipt |
| ultieconomy.pay.pay-currency | Transfer cash in a named currency to another online player, same tax and atomicity behaviour, and the same two lines naming the net amount credited. Naming the primary currency (`coins` by default) uses the account wallet the row above shows — the primary currency has one wallet (UltiKits/UltiEconomy#25) A currency identifier that names no configured currency is refused with `economy.error.currency_not_found` (`Currency not found` under `language: en`) before any balance is read or written, and the identifier is trimmed to its canonical form first (`CurrencyManager#resolve`; UltiKits/UltiEconomy#13, fixed -- earlier versions passed it on unchecked and answered with the generic failure line). | command | `/pay <player> <amount> <currency>` | ultieconomy.pay | player | player | brief | PayCommand#onPayWithCurrency |

## Money (balance display)

`MoneyCommand` — class-level `@CmdExecutor(permission = "ultieconomy.money", alias = {"money",
"bal"})`.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.money.balance | View the sender's own primary-currency cash, bank, and total-wealth figures in one block. Under `language: en`: `=== Economy System ===`, `Your balance: …`, `Your bank balance: …`, `Total wealth: …` (the three body lines rendered raw Chinese source text before this fix, UltiKits/UltiEconomy#14) | command | `/money` | ultieconomy.money | player | player | brief | MoneyCommand#onBalance |
| ultieconomy.money.balance-currency | Same three-figure view, scoped to a named currency. Same four lines as the row above, the header naming the currency. Naming the primary currency (`coins` by default) uses the account wallet the row above shows — the primary currency has one wallet (UltiKits/UltiEconomy#25), so `/money coins` shows the same three figures as `/money` | command | `/money <currency>` | ultieconomy.money | player | player | brief | MoneyCommand#onCurrencyBalance |

## Money Notes

`NoteCommand` — class-level `@CmdExecutor(permission = "ultieconomy.note", alias = {"note"})` —
plus `NoteRedeemListener`, an `@EventListener` reacting to a right-click while holding a note.
A note is a `Material.PAPER` `ItemStack` carrying its currency id, face value, creator UUID, and
creation timestamp in its `PersistentDataContainer` (`MoneyNoteFactory#applyNoteData`); redemption
reads that data back and credits the redeeming player, decrementing the stack by one. Unlike the
sections above, note creation, redemption and help use `Messages` and the English and Chinese
catalogues. Newly issued item names and lore use the issuer's locale; the note's persistent keys
and types, not its display text, determine redemption.
Both creation commands require a finite, positive amount. They reject NaN, either infinity
and numeric overflow with `Invalid amount` in English before creating an item or charging cash.
The economy service also rejects non-finite amounts for all cash and bank changes in both wallets.
Both creation commands check storage space and confirm insertion before charging the wallet.
If the note does not fit, the player gets a message and keeps their cash. If payment fails,
the command removes the inserted note. Neither case drops an item or reports success.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.note.create | Convert primary-currency cash into a physical, tradeable money-note item. New notes in every currency show the same truncated cents as creation and redemption messages and retain their full value | command | `/note <amount>` | ultieconomy.note | player | player | brief | NoteCommand#onCreateNote |
| ultieconomy.note.create-currency | Create a money note for a named currency, paid from that currency's wallet. Naming the primary currency (`coins` by default) uses the account wallet the row above shows — the primary currency has one wallet (UltiKits/UltiEconomy#25): `/note <amount> coins` is paid from the same cash `/note <amount>` is, and redeeming either note credits it back there | command | `/note <amount> <currency>` | ultieconomy.note | player | player | brief | NoteCommand#onCreateCurrencyNote |
| ultieconomy.note.redeem | Redeem the money note currently held in the main hand via command, crediting its face value in its own currency and removing one from the stack. A note whose currency is no longer in `config/currencies.yml` (neither the primary currency nor any configured one) is refused by design (maintainer decision 2026-10-04, UltiKits/UltiEconomy#37): nothing is credited, the note is kept, the player is sent `This money note is in <currency>, a currency this server no longer has. It was not redeemed, and you keep it.` (red, under `language: en`) and the console logs one WARN naming the player, the value and the currency; adding the currency back makes such notes redeemable. Before, a player who still had a wallet row for the removed currency redeemed the note into that hidden wallet | command | `/note redeem` | ultieconomy.note | player | player | brief | NoteCommand#onRedeem |
| ultieconomy.note.redeem-onuse | Redeem a held money note by right-clicking (air or a block) instead of running a command — reads and credits the note identically to `ultieconomy.note.redeem` (including the refusal of a note whose currency is no longer configured, UltiKits/UltiEconomy#37), then unconditionally cancels the interaction event regardless of whether the credit succeeded | event | right-click while holding a money-note item | n/a | n/a | player | brief | NoteRedeemListener#onInteract |

## Admin

`EcoAdminCommand` — class-level `@CmdExecutor(permission = "ultieconomy.admin", alias =
{"eco"})`, no `@CmdTarget` anywhere on the class (resolves to `both`). Console-compatible and
supports offline targets via `Bukkit#getOfflinePlayer`.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.admin.check | View a target player's primary-currency cash, bank, and total wealth. Under `language: en`: `<target>'s balance: …`, `<target>'s bank balance: …`, `Total wealth: …` (UltiKits/UltiEconomy#14) | command | `/eco check <player>` | ultieconomy.admin | both | admin | brief | EcoAdminCommand#onCheck |
| ultieconomy.admin.check-currency | Same view scoped to a named currency. Same lines as the row above. Naming the primary currency (`coins` by default) uses the account wallet the row above shows — the primary currency has one wallet (UltiKits/UltiEconomy#25) | command | `/eco check <player> <currency>` | ultieconomy.admin | both | admin | brief | EcoAdminCommand#onCheckCurrency |
| ultieconomy.admin.give | Add primary-currency cash to a target player's balance, online or offline. Success line: `Gave <target> <amount>` under `language: en` | command | `/eco give <player> <amount>` | ultieconomy.admin | both | admin | brief | EcoAdminCommand#onGive |
| ultieconomy.admin.give-currency | Add cash in a named currency. Naming the primary currency (`coins` by default) uses the account wallet the row above shows — the primary currency has one wallet (UltiKits/UltiEconomy#25). Success line as `ultieconomy.admin.give` | command | `/eco give <player> <amount> <currency>` | ultieconomy.admin | both | admin | brief | EcoAdminCommand#onGiveCurrency |
| ultieconomy.admin.set | Set a target player's primary-currency cash balance outright. Success line: `Set <target>'s balance to <amount>` under `language: en` | command | `/eco set <player> <amount>` | ultieconomy.admin | both | admin | brief | EcoAdminCommand#onSet |
| ultieconomy.admin.set-currency | Set a named currency's cash balance outright. Naming the primary currency (`coins` by default) uses the account wallet the row above shows — the primary currency has one wallet (UltiKits/UltiEconomy#25). Success line as `ultieconomy.admin.set` | command | `/eco set <player> <amount> <currency>` | ultieconomy.admin | both | admin | brief | EcoAdminCommand#onSetCurrency |
| ultieconomy.admin.take | Deduct primary-currency cash from a target player's balance, refusing if insufficient. Success line: `Took <amount> from <target>` under `language: en` | command | `/eco take <player> <amount>` | ultieconomy.admin | both | admin | brief | EcoAdminCommand#onTake |
| ultieconomy.admin.take-currency | Deduct cash in a named currency. Naming the primary currency (`coins` by default) uses the account wallet the row above shows — the primary currency has one wallet (UltiKits/UltiEconomy#25). Success line as `ultieconomy.admin.take` | command | `/eco take <player> <amount> <currency>` | ultieconomy.admin | both | admin | brief | EcoAdminCommand#onTakeCurrency |
| ultieconomy.admin.treasury | List the tax treasury's balance for every configured currency in one pass. This row's own messages localize correctly | command | `/eco treasury` | ultieconomy.admin | both | admin | brief | EcoAdminCommand#onTreasury |
| ultieconomy.admin.treasury-withdraw | Withdraw from the primary-currency treasury balance built up by transaction-tax collection. Refuses if `TaxService` was not constructed (never actually null in this class's own constructor, so this branch is presently unreachable through this command). This row's messages localize correctly | command | `/eco treasury withdraw <amount>` | ultieconomy.admin | both | admin | detailed | EcoAdminCommand#onTreasuryWithdraw |
| ultieconomy.admin.treasury-withdraw-currency | Withdraw from a named non-primary currency's treasury balance. Messages localize correctly | command | `/eco treasury withdraw <amount> <currency>` | ultieconomy.admin | both | admin | detailed | EcoAdminCommand#onTreasuryWithdrawCurrency |

## Currencies

For secondary currencies, write `initial-cash`, `min-deposit` and `max-bank-balance` as YAML
numbers without quotes. At startup, each nonnumeric value (including quoted numbers) logs
one warning naming the file, currency, setting, parsed value and fallback. For example,
`off` appears as `false` and `{amount: 25}` appears as `{amount=25}`. Bukkit treats explicit
YAML nulls (`null`, `~` or a blank value) as missing keys. Missing settings
use the same defaults silently, 0 for starting cash and minimum deposit and -1 for the bank
cap (UltiKits/UltiEconomy#98).

`CurrencyManager`, constructed once per `UltiEconomy` instance from `config/currencies.yml`
(loaded directly via `YamlConfiguration`, **not** an `@ConfigEntity`/`@ConfigEntry`-bound class —
the module's only `@ConfigEntity` is `EconomyConfig`, bound to `config/config.yml`). Every
currency other than the shipped default (`coins`) is added by hand-editing this file; there is no
in-game command to define, edit, or remove a currency. Exactly one currency must be marked
`primary: true` — the constructor throws `IllegalStateException` at plugin load if zero or more
than one currency claims it, which surfaces as a failed module load, not a graceful runtime
refusal.

If `config/currencies.yml` is absent when services start, UltiEconomy reads the bundled file
from its JAR. An existing file takes precedence and remains unchanged. If it lacks the
`currencies` section, module startup fails (UltiKits/UltiEconomy#91).

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.config.currencies.currencies | The full currency-definition map, each entry `{display-name, symbol, initial-cash, bank-enabled, min-deposit, max-bank-balance, primary}`; exactly one entry must set `primary: true` (otherwise the module is refused at load). No currency id can contain a `.` — Bukkit reads it in a key as a path separator — which is what keeps `ultieconomy.persistence.primary-wallet-merge`'s row markers (`~merging-into-account.marker:…`) apart from every currency. Every non-primary currency has its own wallet (a `currency_balances` row per player) governed by its own entry. The primary currency is the one Vault exposes, and its one wallet is the account (`economy_accounts`); its starting cash, bank switch, minimum deposit and bank cap come from `config/config.yml`, so the primary entry's `initial-cash`, `bank-enabled`, `min-deposit` and `max-bank-balance` are not read, and neither are its `display-name` and `symbol`: the primary currency shows `config.yml`'s `currency-name` and `currency-symbol` (UltiKits/UltiEconomy#32). A `display-name` or `symbol` in the primary entry that differs from `config.yml` and is not the shipped value (`Coins` or this jar's name for it in any language; `$`) logs the same kind of WARN naming both files, both keys and both values; the shipped value simply follows `config.yml` and logs nothing. When one of those four is present in the primary entry with a value different from `config.yml`'s `initial-cash`, `bank.enabled`, `bank.min-deposit` or `bank.max-balance`, loading logs one WARN per setting naming both files, both keys and both values and saying the `config.yml` value applies; an absent or agreeing setting logs nothing (a bank cap that is neither `-1` nor above 0 means "no cap" in both files, so `0` and `-1` agree) (maintainer decision 2026-09-24, UltiKits/UltiEconomy#25). Each non-primary currency requires finite, nonnegative `initial-cash`. Invalid values fall back to 0 for new wallets. At startup a warning names the currency, setting, rejected value and fallback. A non-primary currency's `max-bank-balance` must be `-1` (no cap) or above 0: any other value (`0`, another negative, `.inf`) is not used — the currency has no cap (`-1`) — and loading logs one WARN per such currency naming the file, the key, the value as written and the default (`currencies.<id>.max-bank-balance in config/currencies.yml is 0, which is outside -1 (no cap) or above 0; the default -1 is used instead. Set a value in that range and restart the server (currencies.yml is read when the module loads).` under `language: en`); before, `0` silently meant no cap (UltiKits/UltiEconomy#35) | config | `config/currencies.yml: currencies (default: 1 entry, "coins", primary)` | n/a | n/a | admin | detailed | CurrencyManager#CurrencyManager, StartupWarnings#logPrimaryCurrencyConflicts, StartupWarnings#logRefusedCurrencyBankCaps, StartupWarnings#logRefusedInitialCash |

## Vault and PlaceholderAPI registration

Boot-time behaviour driven by `UltiEconomy#registerSelf()`, gated on the presence of a soft
dependency rather than on any config key — no `@ConditionalOnConfig` is involved in either
registration row — plus the matching unload-time Vault and PlaceholderAPI deregistration in
`UltiEconomy#onUnregister()`.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.vault.register | Register `VaultEconomyProvider` as the server's Vault `Economy` service at `ServicePriority.Normal`, only if the `Vault` plugin is present — the hard dependency declared in `plugin.yml`, so in practice this always runs. For existing accounts, both signs of zero succeed without a write on OfflinePlayer deposits and withdrawals. Negative and non-finite amounts fail (#74). Currency formatting truncates to two decimal places for Vault and both service overloads, preserving fractional balances and exact affordability checks (#77). Successful deposits and withdrawals report the balance from the conditional write (#79) | event | install/enable this module with Vault present | n/a | n/a | internal | none | UltiEconomy#registerSelf |
| ultieconomy.vault.create-account | For either OfflinePlayer overload, only the caller that inserts the primary account returns `true`. A concurrent loser or a later call returns `false` (#86). | persistence | Vault `Economy#createPlayerAccount` | n/a | n/a | internal | detailed | VaultEconomyProvider#createPlayerAccount, EconomyServiceImpl#createAccountIfAbsent |
| ultieconomy.placeholder.register | Register `EconomyPlaceholderExpansion` with PlaceholderAPI, only if the `PlaceholderAPI` plugin is present (soft dependency). The expansion class lives outside the package the framework scans at load (`com.ultikits.plugins.placeholderapi.economy`), so a server without PlaceholderAPI loads the module with no class-load error (UltiKits/UltiEconomy#20, fixed; earlier versions logged a `NoClassDefFoundError` and a skipped-class summary at every boot without PlaceholderAPI) | event | install/enable this module with PlaceholderAPI present | n/a | n/a | internal | none | UltiEconomy#registerSelf |
| ultieconomy.placeholder.unregister | When this module unloads (for example `/upm uninstall UltiTools-Economy` at runtime), unregister the `EconomyPlaceholderExpansion` it registered and forget it, after the Vault deregistration; null-guarded, so a module that never registered one (no PlaceholderAPI) makes no call (UltiKits/UltiEconomy#23, fixed; earlier versions kept the expansion registered, answering `%ultieconomy_...%` from the unloaded module until a restart) | event | unload this module with PlaceholderAPI present | n/a | n/a | internal | none | UltiEconomy#onUnregister |
| ultieconomy.vault.unregister | When this module unloads (for example `/upm uninstall UltiTools-Economy` at runtime), remove the `VaultEconomyProvider` it created from Bukkit's services manager for `Economy.class`; null-guarded, so a module whose `registerSelf` never created a provider makes no call. This module's own hook must do it: `ultieconomy.vault.register` names the `Vault` plugin as the registration's owner, and the framework's own unload steps (`UltiToolsPlugin#unregisterSelf`) only unregister this module's commands and listeners (UltiKits/UltiEconomy#22) | event | unload this module at runtime, e.g. `/upm uninstall UltiTools-Economy` | n/a | n/a | internal | none | UltiEconomy#onUnregister |

## Player join

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.player.join-init | On a player's first (or any) join, create their primary-currency account if absent (crediting `config/config.yml`'s `initial-cash`, once), then create a per-currency balance row for every currently-configured non-primary currency they do not already have one for. No per-currency row is created for the primary currency, whose one wallet is the account (UltiKits/UltiEconomy#25) | event | join the server as any player | n/a | n/a | internal | none | PlayerJoinListener#onPlayerJoin |

## Scheduled tasks

Both tasks are registered by the framework's `TaskManager` from a config-bound `@Scheduled`
method (UltiTools 6.3.0, UltiKits/UltiTools-Reborn#531), once when the module loads, on the main
thread (a binding is sync only). The interval is read in seconds from `interest.interval` /
`leaderboard.update-interval` in `config/config.yml`; the default lives only in the `EconomyConfig`
field. The original 7.1.0 log format omits the owner segment shown below. Each registration logs one INFO line, `Registered config-bound @Scheduled task:
<Class>.<method> (owner: UltiTools-Economy) (delay=<d>, period=<p>, async=false, config=EconomyConfig, periodKey=<key>=<n>s…)`.
`/ul reload UltiTools-Economy` does not register them again: it applies a changed interval to the
running task, keeping its place in its cycle (the next run is the last run -- or, before the first,
the load -- plus the new interval, or the next tick if that has passed), and logs one INFO line
`rescheduled config-bound @Scheduled task <Class>.<method> (owner: UltiTools-Economy) after reload`; an unchanged value leaves
the task alone. A value below 1 or above 107374182 seconds refuses the module at load, naming the
key; at reload it is not applied, the running value is kept and a WARNING names the key. Unloading
the module (`/upm uninstall UltiTools-Economy`, server shutdown) cancels both through
`PluginManager#unregister`. The binding needs `api-version: 630` in `plugin.yml`: an older framework
would drop it silently and run the method once at load, so it refuses the module instead. Before
this release neither task existed (UltiKits/UltiEconomy#15): nothing called `distributeInterest()` or
either refresh method, so no interest was ever paid and every leaderboard placeholder read an empty
cache.

`InterestService` is no longer `@ConditionalOnConfig` on `interest.enabled`: the service always
exists and the switch is read at every run instead, so turning interest on or off with
`/ul reload UltiTools-Economy` takes effect at the next payment.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.scheduled.interest-payment | Every `interest.interval` seconds (1800 by default, 36000 ticks; the first run one interval after the module loads, not at load), if `interest.enabled` is `true` at that moment: every positive primary-currency bank balance on the account row (`PlayerAccountEntity` — the balance `/bank`, `/money`, `/eco check <player>` and Vault show) and every positive bank balance in each other currency whose `bank-enabled` is `true` (`CurrencyBalanceEntity`) is credited `balance × interest.rate`, capped at `interest.max-interest` when that is above 0 and never taking the balance above its bank maximum (`bank.max-balance` for the primary account, the currency's own `max-bank-balance` otherwise, when above 0; a balance at the maximum gets nothing). Unloading stops further credits after any write already in progress. The trigger snapshots payment terms and online recipients. An asynchronous worker scans storage and skips overlapping triggers. SQLite scans both wallet tables in disjoint ID ranges of at most 128 rows per read so deposits can commit between reads. Each eligible row is written by a conditional write (`updateIf`) that applies only while the row still holds the cash and bank read — if another server changed it in between, the row is read again by id and its interest worked out again from the stored balance, at most 3 attempts (UltiKits/UltiEconomy#41); the owner, if online at dispatch and delivery, is sent a chat line only after that write succeeded, and a failed write is logged (`Interest payment: failed to write a bank balance, it was not credited: <reason>` under `language: en`) and leaves the row unchanged — a write that throws, and on every storage type a write that matches no stored row because another writer removed the row after the payment read it, the reason then reading `The stored balance row no longer exists (another writer removed it after this payment read it)` (UltiKits/UltiEconomy#40), and a row that kept changing on all 3 attempts, the reason then reading `The stored row kept changing while this write was retried (another server is writing it); nothing was written`. If the switch is `false` the run reads no account and sends nothing. Every server that runs this task pays every balance in its database, so servers sharing one database must have interest on for exactly one of them (the boot warning says so). The account row is the primary currency's only wallet (UltiKits/UltiEconomy#25): no per-currency row is created for it; should one exist, it earns nothing, so a player is paid once for the primary currency and the per-payment cap is `interest.max-interest` | scheduled | automatic while the module is loaded; `interest.enabled` and `interest.interval` in `config/config.yml` | n/a | n/a | admin | detailed | InterestService#payInterestIfEnabled |
| ultieconomy.scheduled.leaderboard-refresh | Start an asynchronous rebuild of the cached wealth leaderboards at load (delay 0), then every `leaderboard.update-interval` seconds (60 by default, 1200 ticks) — the primary leaderboard from every account's cash + bank, and one leaderboard per configured currency: a non-primary currency's from its balance rows, the primary currency's the primary leaderboard itself (UltiKits/UltiEconomy#25). SQLite reads at most 128 rows at a time. The worker publishes all boards together. Overlapping triggers are skipped. Direct callers and placeholders see empty boards until the first success and retain the last complete result during a refresh or after a failure | scheduled | automatic while the module is loaded; `leaderboard.update-interval` in `config/config.yml`, no on/off switch | n/a | n/a | internal | brief | LeaderboardService#scheduleRefresh |

## Leaderboard placeholders

`EconomyPlaceholderExpansion` (identifier `ultieconomy`), registered per
`ultieconomy.placeholder.register` above. The rank and top-N placeholders read the caches
`ultieconomy.scheduled.leaderboard-refresh` rebuilds every `leaderboard.update-interval` seconds (60 by
default). Changes appear after the next successful asynchronous refresh.

12 distinct placeholder-parameter branches exist across `onRequest`, `handleCurrencyPlaceholder`,
and `handleTopPlaceholder` (5 unscoped: `cash`/`bank`/`total`/`cash_formatted`/`rank`; 5 identical
branches re-dispatched per named currency via a `<currencyId>_<type>` prefix; 2 leaderboard-only:
`top_name_<N>`/`top_balance_<N>`), catalogued below as 8 rows — the 5 currency-scoped branches
share `handleCurrencyPlaceholder`'s logic exactly and are bundled into one row rather than
restated five times. All monetary placeholders truncate to two decimals, including leaderboard
balances. Raw values omit the currency symbol and grouping separators.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.placeholder.bank | Primary-currency bank balance, raw two-decimal number, no currency symbol | placeholder | `%ultieconomy_bank%` | n/a | n/a | admin | brief | EconomyPlaceholderExpansion#onRequest |
| ultieconomy.placeholder.cash | Primary-currency cash balance, raw two-decimal number, no currency symbol | placeholder | `%ultieconomy_cash%` | n/a | n/a | admin | brief | EconomyPlaceholderExpansion#onRequest |
| ultieconomy.placeholder.cash-formatted | Primary-currency cash balance with the configured currency symbol prefixed | placeholder | `%ultieconomy_cash_formatted%` | n/a | n/a | admin | brief | EconomyPlaceholderExpansion#onRequest |
| ultieconomy.placeholder.currency-scoped | Any of `cash`/`bank`/`total`/`cash_formatted`/`rank`, scoped to a named currency instead of the primary one, dispatched by a `<currencyId>_` prefix recognised only when `currencyManager.hasCurrency(...)` matches. `_rank` reads that currency's own leaderboard as of the last refresh (`ultieconomy.scheduled.leaderboard-refresh`) and falls back to the primary-currency rank while that currency's leaderboard is empty. Naming the primary currency (`%ultieconomy_coins_cash%` and the rest) reads the account wallet and the primary leaderboard, the same values as the unprefixed placeholders (UltiKits/UltiEconomy#25) | placeholder | `%ultieconomy_<currency>_cash%`, `%ultieconomy_<currency>_bank%`, `%ultieconomy_<currency>_total%`, `%ultieconomy_<currency>_cash_formatted%`, `%ultieconomy_<currency>_rank%` | n/a | n/a | admin | detailed | EconomyPlaceholderExpansion#handleCurrencyPlaceholder |
| ultieconomy.placeholder.rank | Sender's 1-based primary-currency wealth rank (cash + bank) as of the last leaderboard refresh, or `-` if the sender is not in it (for example an account created since that refresh) | placeholder | `%ultieconomy_rank%` | n/a | n/a | admin | brief | EconomyPlaceholderExpansion#onRequest |
| ultieconomy.placeholder.top-balance | Total wealth (cash + bank) of the Nth-ranked player, 1-based, as of the last leaderboard refresh, as a raw two-decimal number; `0.00` when fewer than N accounts exist | placeholder | `%ultieconomy_top_balance_<N>%` | n/a | n/a | admin | brief | EconomyPlaceholderExpansion#getTopBalance |
| ultieconomy.placeholder.top-name | Name of the Nth-ranked player, 1-based, as of the last leaderboard refresh; `-` when fewer than N accounts exist | placeholder | `%ultieconomy_top_name_<N>%` | n/a | n/a | admin | brief | EconomyPlaceholderExpansion#getTopName |
| ultieconomy.placeholder.total | Primary-currency total wealth (cash + bank), raw two-decimal number | placeholder | `%ultieconomy_total%` | n/a | n/a | admin | brief | EconomyPlaceholderExpansion#onRequest |

## Data persistence

### Checking existing SQLite balances (#73)

If a read fails with an invalid double error, run this read-only query on a backup taken
with the server stopped. It bypasses entity decoding and lists suspect rows, including
non-numeric or missing balances. Use a known good backup to establish the correct amounts.
New writes cannot repair previously unreadable rows.

```sql
WITH amounts(source, owner, currency, cash, bank) AS (
    SELECT 'economy_accounts', uuid, NULL, cash, bank FROM economy_accounts
    UNION ALL SELECT 'currency_balances', uuid, currency_id, cash, bank FROM currency_balances
    UNION ALL SELECT 'economy_treasury', NULL, currency_id, balance, 0 FROM economy_treasury
)
SELECT * FROM amounts
WHERE typeof(cash) NOT IN ('integer', 'real') OR typeof(bank) NOT IN ('integer', 'real')
   OR abs(CAST(cash AS REAL)) > 1.7976931348623157e308
   OR abs(CAST(bank AS REAL)) > 1.7976931348623157e308;
```

### Storage guarantees

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.persistence.atomic-transfers | `/pay` and both `EconomyService` transfer overloads run their wallet reads, debit and credit in one `DataOperator#transaction` on the framework's SQLite, MySQL and JSON backends. A refused or throwing credit aborts it, including a credit that wrote before throwing; there is no compensating refund. A process stop before commit leaves neither wallet changed, while a committed transfer survives restart (JSON replays its durable transaction journal). JSON's framework warning when the filesystem cannot force its journal directory still applies to power loss. A relational commit error can have an unknown outcome: it propagates without automatic retry or refund; check both balances before retrying. A transfer joining a caller's active transaction remains subject to that caller's commit. Tax is deposited separately after the wallet transaction returns, retaining the existing log-on-treasury-failure policy; no three-party atomicity is promised. Separate Vault withdrawal/deposit calls made by third-party plugins are not one module transfer (UltiKits/UltiEconomy#44) | persistence | `/pay <player> <amount>` or `/pay <player> <amount> <currency>`; interrupt before credit or restart after success | n/a | n/a | admin | detailed | EconomyServiceImpl#inTransaction, EconomyServiceImpl#transferWithReceipt |
| ultieconomy.persistence.finite-balances | Cash, bank and treasury writes require finite inputs and results on every attempt, including named currencies. A negative or non-finite `initial-cash` triggers a configuration warning naming the currency, rejected value and default. On join, new wallets use 1000 for the primary currency and 0 for each affected named currency. Vault creates only primary accounts and uses the same fallback. The service rejects any non-finite starting balance that bypasses configuration validation (#104). Commands and Vault report invalid amounts on overflow. For non-finite inputs or results, Vault reports zero transferred and the current balance. Refused notes stay in hand, overflowing transfers roll back, and interest skips the affected row. A rejected treasury deposit is logged separately after the wallet transfer. Existing caps still apply (#73). | persistence | Credit a wallet near the double limit | n/a | n/a | admin | detailed | EconomyServiceImpl#change, InterestService#pay, TaxService#depositToTreasury |
| ultieconomy.persistence.balance-restart | A player's primary-currency account (`PlayerAccountEntity`, table `economy_accounts`, the primary currency's only wallet) and every non-primary per-currency balance row (`CurrencyBalanceEntity`, table `currency_balances`) survive a full server restart, in whichever ORM backend the framework is configured to use | persistence | change a balance via any command above, note both the before and after values, restart the server, then read the balance back via the same command | n/a | n/a | admin | none | EconomyServiceImpl#getAccount, EconomyServiceImpl#getBalance |
| ultieconomy.persistence.primary-wallet-merge | Once, when the module loads — first thing in `registerSelf`, so before its Vault provider and PlaceholderAPI expansion are registered, and before the framework registers its commands, listeners and scheduled tasks (all of which follow a successful `registerSelf`): every `currency_balances` row of the primary currency (the second wallet UltiEconomy 2.0.0 kept for it) is added to that player's account — cash to cash, bank to bank, amounts below zero not taken — and removed; a player with only such rows gets an account holding exactly their amounts above zero — an account holding 0 when they hold nothing above zero, so a first join afterwards does not grant `initial-cash` again. One INFO line per merged player (`Primary-currency wallet merge: added <cash> cash and <bank> bank from <player>'s second wallet to their account, which now holds <cash> cash and <bank> bank.` under `language: en`) and one total line; a WARN line for a negative amount, for a player whose merged balance cannot be held exactly — amounts are added as the decimals they print as (0.1 + 0.2 is 0.3), and a sum that overflows, has more significant digits than a balance keeps, or is not a number is not merged (nothing moves, the row stays) — and for a player whose earlier, interrupted merge no longer adds up, or whose rows only have a marker's shape without holding what it records (their rows are left for an operator). Each player's merge marks the rows first, credits the account with absolute values second and removes the rows last, each step durable before the next (the JSON backend is flushed between steps), and only marked rows are ever removed (a start that finds a player's marking interrupted finishes it first), so a start interrupted at any point is completed by the next without adding anything twice (a JSON file torn by a stop mid-rewrite excepted); a start that finds nothing to merge logs nothing. A storage failure logs an ERROR and refuses the module (maintainer decision 2026-09-24, confirmed 2026-09-25; UltiKits/UltiEconomy#25). Servers sharing one database run it one at a time: before merging, a server inserts a claim row with a fixed id into `economy_wallet_merge_claim` (the table's primary key admits one; the table is created only when something is left to merge), changes its heartbeat every 5 seconds at most while merging, and deletes its own claim when done; a server that finds another server's claim logs `Primary-currency wallet merge: another server sharing this database is running the merge (it took the claim at <time>). This server waits for it to finish before UltiEconomy starts.` every 10 seconds and waits, reading only the claim row — during startup, before the server watchdog is armed — until the claim is free, then takes it (one INFO line) and runs the merge, which after a finished merge finds nothing and writes nothing; a claim whose holder and heartbeat have not changed for 30 seconds, by the waiting server's own clock, is taken over with one WARN line and its half-done merge finished without adding anything twice; a holder checks the claim is still its own at every heartbeat and before every write to an account, and one that finds it taken over stops merging (ERROR, module refused); and because a holder that stalls longer than the takeover right after such a check can still resume while another server merges, every write to an account or a second-wallet row applies only while the stored row still holds what this merge read (an account its "before" balances, a row its amounts and the primary currency's id — `DataOperator#updateIf`), and a write that does not apply makes the merge read that player's rows and account again and decide again, never writing on top; an account the merge creates gets an id derived from the player's UUID (a name-based UUID, the same on every server and safe as a JSON file name), which the table's primary key admits once per player (maintainer decision 2026-09-29, UltiKits/UltiEconomy#39); a claim row with no holder or no heartbeat, which the module never writes, refuses the module with an ERROR telling the operator to delete it (maintainer decision 2026-09-25) | persistence | start the server after upgrading from 2.0.0 | n/a | n/a | admin | detailed | PrimaryWalletMerge#run, MergeClaim#runExclusively |
| ultieconomy.persistence.shared-database-writes | New wallets share a stable primary key across servers per UUID and, for secondary balances, currency. Concurrent creators reuse the winning row. Lookups retain legacy IDs and warn on duplicates without combining balances. Servers that share one database do not overwrite each other's balance changes (maintainer decision 2026-10-04, UltiKits/UltiEconomy#41). Every change to a cash or bank balance — `/pay` (both sides), `/deposit`, `/withdraw`, `/eco give`/`take`/`set`, Vault deposits and withdrawals, money notes created and redeemed, the interest payment, and the treasury (transfer tax in, `/eco treasury withdraw` out) — is a conditional write that applies only while the row still holds the balance this server read; when another server changed it in between, the row is read again and the change decided again (it may now be refused, for example for lack of cash), at most 3 attempts. A change that still cannot be written takes the existing failure path: the command or Vault call reports failure and one line is logged (`Failed to update account: The stored row kept changing while this write was retried (another server is writing it); nothing was written` under `language: en`); a transfer whose receiver cannot be credited rolls back its wallet transaction; on MySQL at its default REPEATABLE READ isolation, a transfer's re-read inside its own wallet transaction returns the same snapshot, so a transfer that loses the race cannot succeed on a later attempt and takes the busy path after its 3 attempts, writing nothing (UltiKits/UltiEconomy#60); a transaction tax the treasury could not take is logged. The first tax deposit of a currency creates its treasury row with an id derived from the currency, so two servers create one row. A change that gave up because the row kept changing replies `The balance is being changed on another server right now; please try again.` (under `language: en`) — to the player, the operator, or a Vault caller as `FAILURE` — never "insufficient", since the balance may have been enough. A transfer whose credit is refused or throws a storage error aborts the enclosing transaction instead of writing a refund. Both wallets are committed together; a stop between debit and credit no longer leaves a committed debit alone (UltiKits/UltiEconomy#44; see `ultieconomy.persistence.atomic-transfers`). Database note: the conditional writes are measured on SQLite, the JSON store and MySQL 8+/9 (Connector/J defaults); MariaDB is untested — older MariaDB versions may return fewer decimal digits for a `DOUBLE`, which would make every conditional write to such a balance be refused and the change fail. Before, each server wrote the absolute values it had read, and the other server's change was lost (money created or destroyed). Normal successful single-server balance amounts are unchanged | persistence | two servers changing the same balance at the same moment | n/a | n/a | admin | detailed | EconomyServiceImpl#change, InterestService#pay, TaxService#depositToTreasury, TaxService#withdrawFromTreasury |
| ultieconomy.persistence.treasury-json | Concurrent first deposits for the same currency on one JSON store create one treasury row holding both payments. Each deposit reads and writes in one transaction, including when it joins a caller’s default-isolation transaction. Both callers must commit for both payments to persist (#89). | persistence | Two simultaneous calls to `TaxService#depositToTreasury` | n/a | n/a | internal | detailed | TaxService#depositToTreasury |
| ultieconomy.persistence.treasury-restart | The tax treasury's per-currency balance (`TreasuryEntity`, table `economy_treasury`) survives a full server restart | persistence | collect at least one transaction tax (or run `/eco treasury withdraw`), note the treasury balance via `/eco treasury`, restart the server, then run `/eco treasury` again | n/a | n/a | admin | none | TaxService#getTreasuryBalance |

## Configuration

All 15 `@ConfigEntry` fields declared on the module's one `@ConfigEntity` class,
`EconomyConfig` (confirmed by reading the class field by field, matching the reconciliation
table's `@ConfigEntry` = 15 exactly). **The packaged default resource,
`src/main/resources/config/config.yml`, ships only 11 of these 15 as literal YAML** —
`grep -cE '^[[:space:]]*[a-zA-Z][a-zA-Z0-9_-]*:[[:space:]]*[^[:space:]#]'
src/main/resources/config/config.yml` returns 11 (`initial-cash`, `currency-name`,
`currency-symbol`, `bank.enabled`, `bank.min-deposit`, `bank.max-balance`, `interest.enabled`,
`interest.rate`, `interest.interval`, `interest.max-interest`, `leaderboard.update-interval`);
the packaged file has no
`tax:` section at all. The remaining 4 — every `tax.*` key — are absent from the shipped resource
and are written to the on-disk `plugins/UltiTools/pluginConfig/UltiTools-Economy/config/config.yml`
on the plugin's first boot instead, by
`AbstractConfigEntity#init()`'s own field-reflection loop (it calls `config.save(file)` after
writing each `@ConfigEntry` field's Java-declared default for any key the on-disk file lacks) —
the same "migrated onto disk on first boot if absent" mechanism the framework's own `FEATURES.md`
documents for `ultipanel.commands.blocklist`/`ultipanel.files.editable-roots`. A server that has
booted this module at least once therefore has all 15 keys on disk even though the packaged jar's
default resource ships only 11. `config/currencies.yml` is this module's second shipped yml
resource; it is **not** `@ConfigEntity`-bound (see `## Currencies` above for its own single row)
and — because this module carries exactly one config-per-file checklist row, for the
single `@ConfigEntity` class — its loading is folded into that same
checklist row rather than given a second one; see that row's own Preconditions/Steps for how.

**Two keys are bound to the scheduled tasks:** `interest.interval` and `leaderboard.update-interval`.
Before this release nothing read either (UltiKits/UltiEconomy#15); they now set the two tasks'
intervals through the framework's config-bound `@Scheduled` (UltiKits/UltiTools-Reborn#531), so a
value an operator kept in the file from 1.0.0 or 2.0.0 takes effect on upgrade. See
`## Scheduled tasks` for reload and invalid-value behaviour.

**Language:** every chat, GUI and console line this module writes goes through its
language catalogue with an ASCII key (`economy.money.cash`), so it follows the framework's
`language` setting. Before this fix, 23 of the 44 keys the source passed had no entry in either
catalogue and rendered their raw Chinese source text in every language (UltiKits/UltiEconomy#14),
and the help headers, the money note's name and lore, both startup warnings and three console
error lines were fixed English. Two JUnit guards (`UltiEconomyLanguageCatalogueTest`,
`UltiEconomyCjkLiteralScopeTest`) now fail the build on a missing key or on Chinese text outside a
catalogue. The exception messages `CurrencyManager` throws for a malformed `currencies.yml` stay
English: they are messages to code, reported by the framework, not lines this module shows. The
refusal texts the Vault bridge returns to a calling plugin (insufficient funds, a negative amount, a
failed deposit, shared banks not supported) follow the language, because shop and sign plugins show
them to the player; only the deprecated name-based Vault methods keep a fixed English text.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.config.config.bank.enabled | Enable the bank feature (primary-currency deposit/withdraw); gates `BankCommand`/`DepositCommand`/`WithdrawCommand`'s primary-currency mappings only, not their currency-aware siblings. It does not gate the interest payment: with `interest.enabled: true`, an existing positive primary bank balance keeps earning interest while this is `false` (`InterestService#distributeInterest` does not read it) | config | `config/config.yml: bank.enabled (default: true)` | n/a | n/a | admin | detailed | EconomyConfig#isBankEnabled |
| ultieconomy.config.config.bank.max-balance | Maximum primary-currency bank balance a deposit may not exceed, and that an interest payment never takes a balance above (a balance at the maximum earns nothing; one below it earns at most the room left); `-1` means unlimited, any other value must be above 0. A value that is neither — `0` or another negative, or an infinite `.inf` — is not used: the default `-1` (no cap) is, and a warning names the key, the value as written and the default (`bank.max-balance in <file> is 0, which is outside -1 (no cap) or above 0; the default -1 is used instead. Set a value in that range and run /ul reload UltiTools-Economy.` under `language: en`), at start-up and after every reload; the file is not rewritten. Before, every reader checked the cap as "above 0", so `0` silently meant no cap (UltiKits/UltiEconomy#35) | config | `config/config.yml: bank.max-balance (default: -1)` | n/a | n/a | admin | detailed | DepositCommand#onDeposit, ConfigRanges#enforce |
| ultieconomy.config.config.bank.min-deposit | Minimum amount accepted by a single primary-currency deposit | config | `config/config.yml: bank.min-deposit (default: 100.0)` | n/a | n/a | admin | brief | DepositCommand#onDeposit |
| ultieconomy.config.config.currency-name | The primary currency display name. A missing value or the historical defaults `Coins` and `金币` render via `Messages` per recipient; Vault uses the server fallback locale. A customised name and its legacy colours are retained; the module never saves the name back to disk. | config | `config/config.yml: currency-name` | n/a | n/a | admin | detailed | EconomyConfig#usesBuiltInCurrencyName, EconomyText#currencyName |
| ultieconomy.config.config.currency-symbol | Symbol prefixed to every primary-currency amount a path formats without naming a currency (`/money`, `/bank`, `/pay <player> <amount>`, `%ultieconomy_cash_formatted%`, …). A path that names the primary currency (`/money coins`, `%ultieconomy_coins_cash_formatted%`, …) formats the same wallet with this symbol too: `config.yml` owns the primary currency's name and symbol, and the primary entry of `currencies.yml` follows it (maintainer decision 2026-09-27, UltiKits/UltiEconomy#32) | config | `config/config.yml: currency-symbol (default: "$")` | n/a | n/a | admin | brief | EconomyServiceImpl#formatAmount |
| ultieconomy.config.config.initial-cash | Starting cash for a new primary account. A negative or non-finite value falls back to 1000. On load and reload a warning names the primary currency, setting, rejected value and fallback | config | `config/config.yml: initial-cash (default: 1000.0)` | n/a | n/a | admin | detailed | EconomyConfig#getInitialCash, EconomyServiceImpl#getOrCreateAccount |
| ultieconomy.config.config.interest.enabled | Whether each scheduled interest payment (`ultieconomy.scheduled.interest-payment`) pays anything, read at every payment, so a `/ul reload UltiTools-Economy` that changes it applies to the next one. While it is `true`, every boot logs one WARN line from `StartupWarnings#log` naming the rate, the configured `interest.interval`, the cap (or that there is none) and how to turn it off. Declared default and shipped value `false`; a file written by 1.0.0 or 2.0.0 holds `true` (their shipped value) unless edited, and on upgrade that value applies (UltiKits/UltiEconomy#15) | config | `config/config.yml: interest.enabled (default: false; a file written by 1.0.0 or 2.0.0 holds true)` | n/a | n/a | admin | detailed | InterestService#payInterestIfEnabled, StartupWarnings#log |
| ultieconomy.config.config.interest.interval | Seconds between scheduled interest payments, and before the first one after load, bound to `ultieconomy.scheduled.interest-payment`; 1 to 107374182. `/ul reload UltiTools-Economy` applies a change keeping the payment's place in its cycle (never paid early, never postponed); an invalid value refuses the whole economy module at load -- the Vault economy provider and every command included, even while `interest.enabled` is `false` -- and at reload is ignored with a WARNING naming the key. The value in an upgraded file applies: 1.0.0 and 2.0.0 shipped `1800` but nothing read it (UltiKits/UltiEconomy#15, UltiKits/UltiTools-Reborn#531) | config | `config/config.yml: interest.interval (default: 1800)` | n/a | n/a | admin | detailed | InterestService#payInterestIfEnabled |
| ultieconomy.config.config.interest.max-interest | Cap on a single interest payment to a single balance; `-1` or `0` means no cap. A value other than `-1` below 0 is not used: the default `10000` is, and a warning names the key, the value as written and the default, at load and after every reload (maintainer decision 2026-09-27, UltiKits/UltiEconomy#29) | config | `config/config.yml: interest.max-interest (default: 10000.0)` | n/a | n/a | admin | brief | InterestService#distributeInterest |
| ultieconomy.config.config.interest.rate | Fraction of a positive bank balance credited at each scheduled payment (0.03 = 3% per payment; payments every `interest.interval` seconds), from 0 to 1. A value outside 0 to 1 is not used: the default `0.03` is, and a warning names the key, the value as written and the default, at load and after every reload — a typo such as `rate: 3` would otherwise pay 300% per payment (maintainer decision 2026-09-27, UltiKits/UltiEconomy#29) | config | `config/config.yml: interest.rate (default: 0.03)` | n/a | n/a | admin | brief | InterestService#distributeInterest |
| ultieconomy.config.config.leaderboard.update-interval | Seconds between leaderboard refreshes, bound to `ultieconomy.scheduled.leaderboard-refresh` (the first refresh starts at load); 1 to 107374182, applied at `/ul reload` the same way as `interest.interval`; an invalid value refuses the whole economy module at load, Vault provider included (UltiKits/UltiEconomy#15, UltiKits/UltiTools-Reborn#531) | config | `config/config.yml: leaderboard.update-interval (default: 60)` | n/a | n/a | admin | brief | LeaderboardService#scheduleRefresh |
| ultieconomy.config.config.tax.enabled | Master switch over all taxation, read at every transfer (UltiKits/UltiEconomy#16): while `false`, `TaxService#calculateTransactionTax` returns 0 before looking at `tax.transaction-tax.*`, so both `EconomyServiceImpl#transfer` overloads credit the receiver the full amount and deposit nothing into the treasury; while `true`, the transaction tax applies as `tax.transaction-tax.enabled`/`.rate` say. A `/ul reload UltiTools-Economy` that changes it applies to the next transfer. While it is `false`, every boot logs one WARN line from `StartupWarnings#log` saying no transaction tax is collected and how to turn it back on. The treasury commands (`/eco treasury ...`) are not taxation and are not gated by it. The declared default is `true`, but it reaches only a file that lacks the key: every server that has run 2.0.0 (the release that added the tax settings) had `false` written into its file on first boot (the then-declared default) and keeps that value | config | `config/config.yml: tax.enabled (default: true; a file written by 2.0.0 holds false, see the Feature text)` | n/a | n/a | admin | detailed | TaxService#calculateTransactionTax, StartupWarnings#log |
| ultieconomy.config.config.tax.transaction-tax.enabled | Enable a transaction tax deducted from a `/pay` transfer only, deposited into the treasury; has an effect only while the master switch `tax.enabled` is `true` (UltiKits/UltiEconomy#16). `EcoAdminCommand#onGive`/`#onTake`/`#onSet` call `EconomyService#addCash`/`#takeCash`/`#setCash` directly, never `#transfer` — `TaxService#calculateTransactionTax` is invoked only from `EconomyServiceImpl#transfer`'s two overloads (the code path behind `/pay` and `/pay ... <currency>`), so the admin commands neither deduct tax nor deposit anything into the treasury regardless of this key | config | `config/config.yml: tax.transaction-tax.enabled (default: true)` | n/a | n/a | admin | detailed | TaxService#calculateTransactionTax, EconomyServiceImpl#transfer |
| ultieconomy.config.config.tax.transaction-tax.exempt-permission | Permission node that exempts a player from the transaction tax: a `/pay` (either form) by an online sender holding it credits the full amount and puts nothing in the treasury; a sender without it is taxed as usual (`EconomyServiceImpl#transactionTax`; UltiKits/UltiEconomy#26, fixed -- earlier versions declared the key but never checked it, so holders were taxed like everyone else) | config | `config/config.yml: tax.transaction-tax.exempt-permission (default: "ultieconomy.tax.exempt")` | n/a | n/a | admin | brief | EconomyConfig#getTransactionTaxExemptPermission, EconomyServiceImpl#transactionTax |
| ultieconomy.config.config.tax.transaction-tax.rate | Transaction tax rate applied to every taxed transfer: the fraction of the amount kept as tax, from 0 to 1. A value outside 0 to 1 is not used: the default `0.05` is, and a warning names the key, the value as written and the default, at load and after every reload — a negative rate credited the recipient more than the payer paid, and a rate above 1 credited the recipient a negative amount (the rule the maintainer set on 2026-09-27 for every value the module cannot use, as for `interest.rate`) | config | `config/config.yml: tax.transaction-tax.rate (default: 0.05)` | n/a | n/a | admin | brief | TaxService#calculateTransactionTax |
| ultieconomy.config.config.removed-keys | A setting this module no longer reads that is still in the operator's `config/config.yml` is named once per boot, one WARN line per key: `'<key>' in config/config.yml no longer has any effect and can be deleted from the file: <why it went>` under `language: en`. The framework never deletes a key it no longer declares, so without this line an operator's edited value would silently stop doing anything. Listed keys: `tax.wealth-tax.enabled`, `tax.wealth-tax.interval`, `tax.wealth-tax.exempt-permission` — the wealth tax never collected anything (nothing scheduled it or took money), so its three settings and the uncalled `TaxService#calculateWealthTax` were deleted in 6.3.0; a wealth tax is the feature request UltiKits/UltiEconomy#38 (maintainer decision 2026-09-29, UltiKits/UltiEconomy#27); `leaderboard.display-count` — nothing read it (no command or placeholder shows a fixed number of leaderboard entries; each top-N placeholder names its own N), so it and the uncalled `LeaderboardService#getDefaultDisplayCount` were deleted in 6.3.0 rather than wired (UltiKits/UltiEconomy#36). A file without them, an unreadable file and a fresh install log nothing; the file is not changed | config | `config/config.yml` holding a listed key at start-up | n/a | n/a | admin | brief | RemovedConfigKeys#warnIfStillPresent |

## Language

Every chat, GUI and console line this module writes follows the framework-wide `language` setting
(`plugins/UltiTools/config.yml`); see the note under `## Configuration`.

| ID | Feature | Kind | How to reach | Permission | Target | Tier | Manual | Source |
|---|---|---|---|---|---|---|---|---|
| ultieconomy.i18n.language | Player messages and newly issued note text follow the recipient language; console, config comments and logs use the server fallback. English and Chinese ship in `messages/`; operator overrides are MiniMessage in the module pluginConfig `messages/` directory. Legacy `lang/` text needs manual migration. | config | framework `config.yml: language` and `fallback-language` | n/a | both | admin | detailed | `messages/en.yml`, `messages/zh.yml`, `docs/migration-6x-to-7x.md` |
