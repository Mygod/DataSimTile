# Data SIM Tile

[![Android 7-17](https://img.shields.io/badge/Android-7--17-3DDC84?logo=android&logoColor=white)](mobile/build.gradle.kts)
[![Releases](https://img.shields.io/github/downloads/Mygod/DataSimTile/total.svg)](https://github.com/Mygod/DataSimTile/releases)

[![Get it on Obtainium](https://github.com/ImranR98/Obtainium/raw/main/assets/graphics/badge_obtainium.png)](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/Mygod/DataSimTile)

One quick settings tile to switch the default mobile data SIM. (**Shizuku required**)

This app is useful for:

* Switching mobile data between active SIMs without opening Settings;
* Switching between eSIM profiles when only one eSIM can be active at a time (Android 12+, or Android 10+ if Shizuku
  runs as root);
* Keeping the tile label on the current data SIM name;
* Matching the Settings data-SIM picker behavior by enabling mobile data on the selected SIM after switching.

There is no launcher UI. Long-pressing the tile opens the system SIM settings screen. If Shizuku is unavailable or not
granted, tapping the tile opens the same settings screen.

## Getting started

1. Install and start [Shizuku](https://shizuku.rikka.app/).
2. Install Data SIM Tile.
3. Add the `Data SIM` quick settings tile.
4. Grant the Shizuku permission when prompted.
5. Tap the tile to switch to the next active SIM.

The app cycles through active subscriptions sorted by SIM slot. After switching the default data subscription, it enables
user mobile data on the selected subscription, following AOSP Settings' `SimDialogActivity` data picker behavior. It does
not intentionally disable mobile data on the previous SIM.

If the only active SIM is an eSIM, the tile cycles through the profiles on the same eSIM chip instead. This disables the
current profile and enables the next one, so the phone is offline for several seconds and calls and texts to the previous
number stop arriving. The mobile data setting is left alone. Nothing happens during a phone call, or after an emergency
call or text while the phone waits for emergency services to get back. VoIP calls are only noticed while their app is
using audio, so a silent or held one may be dropped.

## Q & A

### No Shizuku?

The app cannot switch the data SIM by itself. Android keeps the required telephony calls behind privileged permissions,
so Shizuku is the only supported path.

### Why does tapping the tile open SIM settings?

The tile briefly waits for Shizuku if its process is still starting. It opens SIM settings when Shizuku is missing,
permission was denied, Shizuku cannot proxy the privileged Binder call, or the privileged telephony call fails. The tile
distinguishes Shizuku authorization failures from telephony switching failures in its subtitle.

### Why is mobile data enabled after switching?

This matches AOSP Settings' default data SIM picker: Settings changes the default data subscription and then enables user
mobile data for the chosen subscription. Without that second step, switching to a SIM whose per-subscription mobile data
flag is off can leave mobile data disabled.

### Android 6 plz...?

There is no quick setting tile on Android 6.

## Private APIs used / Assumptions for Android customizations

_a.k.a. things that can go wrong if this app doesn't work._

This is a list of stuff that might impact this app's functionality if unavailable.
This is only meant to be an index.
You can read more in the source code.
API restrictions are updated up to [SHA-256 checksum `019c8d7f8961870a416671965e38ea47f43a2bf53fe46fdb0ba381478a3957e6`](https://github.com/Mygod/hiddenapi/commit/d9f00dfd072f922da370e404ad996efe7dee128f).
API qualifiers below describe when this app uses each member.

Greylisted/blacklisted APIs or internal constants: (some constants are hardcoded or implicitly used)

* `Lcom/android/internal/telephony/ISub$Stub;->asInterface(Landroid/os/IBinder;)Lcom/android/internal/telephony/ISub;`
* (since API 35) `Lcom/android/internal/telephony/ISub;->getActiveSubscriptionInfoList(Ljava/lang/String;Ljava/lang/String;Z)Ljava/util/List;,blocked`
* (API 30-34) `Lcom/android/internal/telephony/ISub;->getActiveSubscriptionInfoList(Ljava/lang/String;Ljava/lang/String;)Ljava/util/List;`
* (API 24-29) `Lcom/android/internal/telephony/ISub;->getActiveSubscriptionInfoList(Ljava/lang/String;)Ljava/util/List;`
* (since API 30) `Lcom/android/internal/telephony/ISub;->getAvailableSubscriptionInfoList(Ljava/lang/String;Ljava/lang/String;)Ljava/util/List;,blocked`
* (API 29) `Lcom/android/internal/telephony/ISub;->getAvailableSubscriptionInfoList(Ljava/lang/String;)Ljava/util/List;`
* `Lcom/android/internal/telephony/ISub;->getDefaultDataSubId()I,blocked`
* `Lcom/android/internal/telephony/ISub;->setDefaultDataSubId(I)V,blocked`
* `Lcom/android/internal/telephony/ITelephony$Stub;->asInterface(Landroid/os/IBinder;)Lcom/android/internal/telephony/ITelephony;`
* (since API 33) `Lcom/android/internal/telephony/ITelephony;->setDataEnabledForReason(IIZLjava/lang/String;)V,blocked`
* (API 31-32) `Lcom/android/internal/telephony/ITelephony;->setDataEnabledForReason(IIZ)V`
* (API 28-30) `Lcom/android/internal/telephony/ITelephony;->setUserDataEnabled(IZ)V`
* (API 24-27) `Lcom/android/internal/telephony/ITelephony;->setDataEnabled(IZ)V`
* (since API 29) `Lcom/android/internal/telephony/ITelephony;->getEmergencyCallbackMode(I)Z,max-target-o`
* (since API 29) `Lcom/android/internal/telephony/ITelephony;->isInEmergencySmsMode()Z,blocked`
* (since API 31) `Lcom/android/internal/telephony/ITelephony;->getCallStateForSubscription(ILjava/lang/String;Ljava/lang/String;)I,blocked`
* (API 29-30) `Lcom/android/internal/telephony/ITelephony;->getCallStateForSlot(I)I`
* (since API 29) `Lcom/android/internal/telephony/euicc/IEuiccController$Stub;->asInterface(Landroid/os/IBinder;)Lcom/android/internal/telephony/euicc/IEuiccController;,blocked`
* (since API 33) `Lcom/android/internal/telephony/euicc/IEuiccController;->switchToSubscriptionWithPort(IIILjava/lang/String;Landroid/app/PendingIntent;)V,blocked`
* (API 29-32) `Lcom/android/internal/telephony/euicc/IEuiccController;->switchToSubscription(IILjava/lang/String;Landroid/app/PendingIntent;)V,blocked`

Hidden whitelisted APIs: (same catch as above, however, things in this list are less likely to be broken)

* (since API 29) `Landroid/Manifest$permission;->WRITE_EMBEDDED_SUBSCRIPTIONS:Ljava/lang/String;,sdk,test-api`
* (since API 29) `Landroid/telephony/SubscriptionInfo;->getProfileClass()I,sdk,test-api`
* (since API 29) `Landroid/telephony/SubscriptionManager;->PROFILE_CLASS_PROVISIONING:I,sdk,test-api`

Other:

* (since API 29) The eUICC controller is assumed to be registered with the service manager as `econtroller`.
* (since API 29) After an eSIM profile switch, the phone process is assumed to make the only active SIM the default data
  SIM.
