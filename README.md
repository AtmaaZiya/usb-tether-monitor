# USB Tethering Live Monitor

Samsung Galaxy S24 Ultra (**Android 17 / One UI 9**, geriye dönük Android 16 / API 36 uyumlu) için; yalnızca **USB Tethering** açıkken çalışan, oturum boyunca harcanan mobil veriyi **Live Update** bildirimi olarak (**Now Bar, status bar hapı ve AOD**) gösteren sıfır arka plan tüketimli uygulama.

## Kurulum & İzinler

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
