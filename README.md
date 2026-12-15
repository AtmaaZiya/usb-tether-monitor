# USB Tethering Live Monitor

<<<<<<< HEAD
Samsung Galaxy S24 Ultra (**Android 17 / One UI 9**, geriye dönük Android 16 / API 36 uyumlu) için;
yalnızca USB Tethering açıkken çalışan, oturum boyunca harcanan **Mobil ve Wi-Fi tethering verisini**
Live Update bildirimi olarak (**Now Bar**, status bar hapı ve **AOD**) gösteren sıfır arka plan tüketimli uygulama.

## Kurulum & İzinler
1. GitHub'da `main` dalına push yaptığınızda `.github/workflows/build.yml` otomatik olarak
   `app-debug.apk` çıktısını üretir; veya projeyi Android Studio ile açıp doğrudan cihaza yükleyebilirsiniz.
2. Uygulamada **İzin Durumu** kartındaki izinleri tamamlayın:
   - **Kullanım Erişimi:** Mobil ve Wi-Fi `UID_TETHERING` verisini kesin okumak için.
   - **Bildirim İzni:** Canlı bildirimi göstermek için (`tether_live_v2` kanalı otomatik olarak `IMPORTANCE_DEFAULT` + sessiz/titreşimsiz kurulur).
   - **Canlı Bildirimler:** Now Bar, status bar hapı ve AOD promotion izni için.
   - **Pil → Kısıtlamasız:** One UI 9 arka plan/uyku kısıtını kaldırıp USB takıldığında uygulama kapalıyken de otomatik başlatması için.
3. **Samsung One UI 9 Now Bar kontrolü:**
   - *Ayarlar → Kilit ekranı ve AOD → Now Bar* ekranında canlı bildirimlerin açık olduğundan emin olun.
   - Üçüncü taraf Live Update kısıtı varsa *Geliştirici Seçenekleri → Tüm uygulamalar için canlı bildirimler (Live notifications for all apps)* seçeneğini açın.
=======
Samsung Galaxy S24 Ultra (**Android 17 / One UI 9**, geriye dönük Android 16 / API 36 uyumlu) için; yalnızca **USB Tethering** açıkken çalışan, oturum boyunca harcanan mobil veriyi **Live Update** bildirimi olarak (**Now Bar, status bar hapı ve AOD**) gösteren sıfır arka plan tüketimli uygulama.

## Kurulum & İzinler
>>>>>>> b5f6d5f0c0479470864d6022a9cc0d03a41ca50a

1. **APK Kurulumu:** GitHub'da `main` dalına push yapıldığında `.github/workflows/build.yml` otomatik olarak `app-debug.apk` çıktısını üretir (**Actions → son derleme → Artifacts**). Alternatif olarak projeyi Android Studio ile açıp doğrudan cihaza yükleyebilirsiniz.
2. **APK Kurulumunda Kısıtlanmış Ayarlar Kilidini Açma (Önemli):**
   * Play Store dışından (APK) kurulum yapıldığında Android, **Kullanım Erişimi** iznini varsayılan olarak kilitler.
   * **Ayarlar → Uygulamalar → USB Tether Monitor** sayfasına girin, sağ üstteki **üç nokta (⋮) → Kısıtlanmış ayarlara izin ver** seçeneğini onaylayın.
3. **Uygulama İçi İzinler:** Uygulamadaki **İzin Durumu** kartından tüm izinleri tamamlayın:
   * **Kullanım Erişimi:** Mobil `UID_TETHERING` verisini kesin okumak için.
   * **Bildirim İzni:** Canlı bildirimi göstermek için.
   * **Canlı Bildirimler:** Now Bar, status bar hapı ve AOD promotion izni için.
   * **Pil → Kısıtlamasız:** One UI arka plan/uyku kısıtını kaldırıp USB takıldığında uygulama kapalıyken de otomatik başlatması için.

### ⚠️ One UI 9 Now Bar & Durum Çubuğu Hapı İçin Zorunlu Ayarlar

Bildirimin normal kart yerine **Canlı Bildirim (Now Bar / AOD / durum çubuğu hapı)** olarak görünmesi için şu ayarların **kesinlikle açık** olması gerekir:

1. **Geliştirici Seçenekleri (Zorunlu):**
   * **Ayarlar → Geliştirici seçenekleri → Tüm uygulamalar için canlı bildirimler** (*Live notifications for all apps*) seçeneğini **mutlaka açın**. *(Geliştirici seçenekleri açık değilse: Ayarlar → Telefon hakkında → Yazılım bilgileri → Yapım numarası üzerine 7 kez dokunun.)*
2. **Now Bar Kontrolü:**
   * **Ayarlar → Kilit ekranı ve AOD → Now Bar** menüsünde **Canlı bildirimler** seçeneğinin açık olduğundan emin olun.
3. **Bildirim Kategorisi Önceliği:**
   * Bildirim hâlâ yukarı taşınmıyorsa **Ayarlar → Uygulamalar → USB Tether Monitor → Bildirimler → Bildirim kategorileri** altından kanalın **Sessiz** değil **Uyarı** modunda olduğunu doğrulayın.

### ADB ile Hızlı İzin (Opsiyonel)

```bash
adb shell appops set com.usbtether.livemonitor GET_USAGE_STATS allow
adb shell dumpsys deviceidle whitelist +com.usbtether.livemonitor
<<<<<<< HEAD
```

## Çalışma Mantığı
| Durum | Ne çalışır |
|---|---|
| Kablo takılı değil | **Hiçbir şey** (yalnızca sistemde bekleyen kalıcı bir `JobScheduler` kaydı) |
| Kablo takıldı | `TetherWatchJob` uyandırılır; anlık kontrol yapar ve 3 dk boyunca `TETHER_STATE_CHANGED` + `USB_STATE` dinler |
| USB Tethering açık | `TetherMonitorService` (`connectedDevice` FGS): aktif ağı (Mobil / Wi-Fi) algılar, 60 sn'de bir günceller |
| Mobil ↔ Wi-Fi geçişi | Mevcut harcamayı `carryBytes` olarak kilitler, sıfırlamadan yeni ağ kaynağıyla üstüne eklemeye devam eder |
| Tethering kapandı / kablo çekildi | `stopForeground(STOP_FOREGROUND_REMOVE)` + `stopSelf()` → bildirim anında kalkar |

Veri kaynağı önceliği:
- **Mobil (`TRANSPORT_CELLULAR`):** `NetworkStatsManager (TYPE_MOBILE, UID_TETHERING)` → `/sys/class/net/<ncm0|rndis0|usb0>/statistics` → `TrafficStats` mobil farkı (`≈`)
- **Wi-Fi (`TRANSPORT_WIFI`):** `NetworkStatsManager (TYPE_WIFI, UID_TETHERING)` → `/sys/class/net/<ncm0|rndis0|usb0>/statistics` → `TrafficStats (totalBytes - mobileBytes)` (`≈`)

## Hata Ayıklama
```bash
adb logcat -s TetherMonitor:D
adb shell dumpsys jobscheduler | findstr usbtether
adb shell dumpsys notification --noredact | findstr -i promot
```
=======
>>>>>>> b5f6d5f0c0479470864d6022a9cc0d03a41ca50a
