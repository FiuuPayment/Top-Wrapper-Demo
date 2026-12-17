# Fiuu Tap-on-Phone tester

Sample source for Fiuu Tap-on-Phone (ToP).

This is a **reference app**: it shows how to take a contactless payment with the Fiuu Tap SDK (`com.fiuu.tapsdk`, version 2.0.49), void it, and handle the cases where something goes wrong.

Build it on a real NFC device with **your** App ID and credentials. When a tap sale works here, you can apply the same flow in your own app.

## Documentation

The full integration docs are on the [Fiuu Tap SDK docs site](https://fiuupayment.github.io/Fiuu-Tap-SDK/). This README only covers building and running this app.

| Topic | Page |
| --- | --- |
| Registering your app with Fiuu | [App Registration](https://fiuupayment.github.io/Fiuu-Tap-SDK/docs/setup/app-registration) |
| Setting up the SDK | [Getting Started](https://fiuupayment.github.io/Fiuu-Tap-SDK/docs/getting-started) |
| Taking a payment | [Start a Transaction](https://fiuupayment.github.io/Fiuu-Tap-SDK/docs/transaction/start-transaction) |
| Cancelling and voiding | [Cancel & Void](https://fiuupayment.github.io/Fiuu-Tap-SDK/docs/transaction/cancel-transaction) |
| Unconfirmed payments (`320`) | [Auto-Reversal](https://fiuupayment.github.io/Fiuu-Tap-SDK/docs/auto-reversal) |
| Result codes | [Status Codes](https://fiuupayment.github.io/Fiuu-Tap-SDK/docs/reference/status-codes) |
| Moving from the old SDK | [Migration](https://fiuupayment.github.io/Fiuu-Tap-SDK/docs/migration/overview) |
| Checks before going live | [Merchant Checklist](https://fiuupayment.github.io/Fiuu-Tap-SDK/docs/merchant-checklist) |

## What you can try

| Flow | How |
| --- | --- |
| Sale | Enter an amount, tap **Charge**, present a contactless card |
| PIN | Charge RM 251.00 or more. The SDK opens its own PIN pad |
| Signature | Handled by the SDK when the card asks for it |
| Cancel | Press Back on the payment screen. This shows as cancelled, not failed |
| Unconfirmed payment | Cut the network after the card is read. The app shows the "Payment Unconfirmed" warning and the SDK reverses the sale |
| Void | **Void** on the home screen, filled in from the last approved sale |
| SDK logs | Expand **Developer log** on the home screen |

The app is set to Malaysia (`MY`, `MYR`). To use another market, change `COUNTRY_CODE` and `CURRENCY_CODE` in `FasstapManager.java` and the `MYR` text in `strings.xml` and `activity_main.xml`.

The last sale is only kept in memory. In your own app, save every `purchaseResponse` so you can void any sale later.

## Requirements

- Android Studio with AGP 8.9.1 and Gradle 8.11.1 (JDK 17 or 21)
- Android device with NFC, API 30 (Android 11) or newer. An emulator won't work
- Your App ID and signing certificate SHA-256, registered with Fiuu
- Maven username and token, and SDK credentials, from Fiuu

## Setup

```bash
git clone https://github.com/FiuuPayment/Tap-on-Phone.git
cd Tap-on-Phone
```

### 1. Maven access

The SDK comes from Fiuu's private Maven repository. Put the username and token Fiuu gave you in `~/.gradle/gradle.properties`, outside this project, so they are never committed:

```properties
FIUU_GPR_USER=your_fiuu_username
FIUU_GPR_TOKEN=your_fiuu_token
```

Environment variables with the same names also work.

### 2. Credentials

```bash
cp secrets.properties.example secrets.properties
```

| Key | Used for |
| --- | --- |
| `uniqueId` | Merchant / terminal unique ID |
| `vKey` | Merchant verification key |
| `libAccessKey` / `libSecretKey` | SDK authentication |
| `cert` | Key loading CA certificate |
| `googlePlayProjectNumber` | Optional. Google Cloud project number for Play Integrity |
| `clientId` | Optional. Partner / developer ID |

Gradle fails the build if `secrets.properties` is missing.

Debug builds connect to Fiuu UAT and release builds connect to production. Each needs the credentials for its own environment, so change `secrets.properties` before switching.

### 3. App ID

In `app/build.gradle`, set `applicationId` to **your** App ID. The sample value `com.fiuu.toppayment` is only a placeholder.

### 4. Signing

```bash
cp key.properties.example key.properties
```

Point `storeFile` at the keystore for that App ID and set `storePassword`, `keyPassword`, and `keyAlias`. Debug and release both use this signing config.

### 5. Register the app with Fiuu

Send your App ID and the SHA-256 of your signing certificate to mobile@fiuu.com. If you publish on Google Play with Play App Signing, send the SHA-256 from Play Console as well. An app that isn't registered is refused at setup or payment, often with code `70006`.

```bash
./gradlew signingReport
```

### 6. Run

Connect a device with NFC on, then:

```bash
./gradlew :app:installDebug
```

On first launch the app asks for location (required) and camera (recommended, used for security checks during PIN entry). **Charge** turns on once the status line says "Ready for payment".

Release builds refuse to run while Developer Options or USB debugging is on.

## Sample structure

```
MainActivity  →  FasstapManager  →  TapSDK (com.fiuu:topfiuumslib)
```

```
app/src/main/java/com/fiuu/toppayment/
  SDKTesterApp.java          Registers the reversal listener at app start
  MainActivity.java          Amount keypad, permissions, void dialog, result handling
  FasstapManager.java        Every SDK call: setup, payment, void, reversals
  SuccessPayment.java        Approved sale / void
  FailPayment.java           Declined / error, with the reason and code
  DevLog*.java               On-screen SDK log panel
```
