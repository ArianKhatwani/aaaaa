# Что проверено и что нет

Проверки выполнялись без Paper API (в среде разработки нет сети), поэтому это **не замена** настоящей сборке.

## Проверено автоматически
- **Синтаксис и внутренние ссылки:** `javac` по всем исходникам; ни одного отсутствующего метода или поля в собственных классах плагина
  (единственное «внешнее» — `PapiExpansion.register()`, он наследуется из PlaceholderAPI).
- **Анализ потока** (`-XDshould-stop.ifError=FLOW`): лямбды (effectively final), неинициализированные переменные, `return`, недостижимый код — 0 ошибок.
  Режим проверен на заведомо плохом коде: он эти ошибки находит.
- **SQL:** все 88 запросов из Java проверены на реальном SQLite (`EXPLAIN`) против `schema.sql` — 0 ошибок.
- **Сообщения:** все ключи сообщений из кода есть в `messages.yml`.
- **YAML:** все 12 файлов разбираются, дубликатов ключей нет.
- **Согласованность конфигов с кодом:** каждый эффект улучшения из `upgrades.yml` используется в коде и наоборот; каждый тип задания из `quests.yml`
  двигается кодом; каждый счётчик достижений где-то увеличивается; все категории улучшений существуют.
- **Права:** у каждой админ-подкоманды есть узел в `plugin.yml`.

## НЕ проверено (нужна первая сборка и запуск на сервере)
Типы и вызовы Paper API. Места, где API мог измениться в 1.21.x и где первой сборке стоит уделить внимание:
`Particle.valueOf` (cosmetics, level-up), `Registry.BIOME.getKey`, `Registry.SOUNDS.get`, `Attribute.MAX_HEALTH`,
`Server.showBossBar`, `JavaPlugin.getPluginMeta`, `ItemStack.serializeAsBytes/deserializeBytes`, `Bukkit.getServicesManager().getRegistration` (Vault через рефлексию), `World.getHighestBlockYAt`, Display-сущности (`BlockDisplay/ItemDisplay/TextDisplay/Interaction`, `setTeleportDuration`, `setBrightness`, `setGlowColorOverride`), `Player.hideEntity`, `World.playSound(Location, String, ...)`, `Firework.detonate`, `ItemMeta.setEnchantmentGlintOverride`, `LivingEntity.setPersistent`, создание мобов событий через `World.spawnEntity`.
Поведение в игре (TAB, GUI, захват территорий, войны, события, рынок) на живом сервере не запускалось.

Имена материалов и мобов в YAML (`Material`, `EntityType`) проверяются только при запуске: неверные имена пропускаются или пишут предупреждение в консоль.

Особенно проверьте в игре (на живом сервере): высоту и плавность 3D-шляп (`hats.yml: settings.y-offset`), читаемость цифр на календаре адвент-снеговика,
работу Interaction-хитбокса у подарка/снеговика, анимацию токена (`/clanadmin token test <ник>`).
