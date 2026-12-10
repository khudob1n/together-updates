# Together

Приложение на Kotlin Multiplatform для Android и iOS.

## Обновления Android

Публичный канал обновлений — [GitHub Releases](https://github.com/khudob1n/together-updates/releases). Release-сборка запускает фоновую проверку после первого открытия и затем периодически через Android JobScheduler. Android сам выбирает момент запуска задачи с учётом подключения и системных ограничений. Приложение проверяет SHA-256, идентификатор пакета, номер версии и подпись APK. После загрузки пользователь подтверждает установку через системный установщик. Если уведомления выключены, предложение появится при следующем открытии Together.

Для нового релиза:

1. Соберите APK с большим `versionCode`. Например, `./gradlew :app:assembleRelease -PtogetherVersionCode=3 -PtogetherVersionName=1.2.0`.
2. Выровняйте и подпишите APK тем же ключом, что и у предыдущего релиза, через `zipalign` и `apksigner`. Ключ и пароли храните вне репозитория.
3. Посчитайте SHA-256 **подписанного** APK через `shasum -a 256 Together.apk`.
4. Прикрепите `Together.apk` и `update.json` к новому GitHub Release. Манифест должен ссылаться на APK конкретного тега. Обозначение нового релиза как Latest переключит канал обновлений.

Пример `update.json`:

```json
{
  "versionCode": 3,
  "apkUrl": "https://github.com/khudob1n/together-updates/releases/download/v1.2.0/Together.apk",
  "sha256": "<64 hex characters from shasum>"
}
```

Debug-сборка по умолчанию не проверяет обновления. Параметр `-PtogetherUpdateManifestUrl=https://…/update.json` включает тестовый канал или переопределяет адрес release-сборки. Сборки с разными ключами, включая стандартную debug-подпись и подпись публичных релизов, нельзя обновлять друг поверх друга.

## Обновления iOS

Бета-сборки распространяются через TestFlight, релизы — через App Store. iOS устанавливает обновления через выбранный канал Apple согласно настройкам устройства. APK и Android-манифест к iOS не относятся.
