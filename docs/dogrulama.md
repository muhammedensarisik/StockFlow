# Doğrulama durumu — 8 Aralık 2026

## 8 Aralık: çatışma çözümü ve yeni arayüz

- **Sunucu, `pytest`: 22 test, 0 başarısız.** Hem SQLite'ta hem PostgreSQL 17'de (`TEST_DATABASE_URL`). Eski 10 teste ek olarak:
  - kota dağıtımı
  - kota içindeki satışın reddedilmemesi
  - kotasız cihazın ayrılmış stoğu alamaması
  - kota süresinin dolması (zaman `app.main.now` ile ilerletilir)
  - eşiğin üstüne çıkınca kotanın bırakılması
  - fiziksel çıkışta uyuşmazlık, ve tekrar gelen isteğin ikinci uyuşmazlık açmaması
  - başka cihazların kotasının korunması
  - sayım düzeltmesi ve sayımın stokla eşleşmesi
  - **5 cihaz, 400 adımlı rastgele simülasyon:** geçerli kota içindeki satış hiç reddedilmedi; her adımda `0 ≤ quota_total ≤ stock`.
- **Android, `:app:testDebugUnitTest`: 24 test, 0 başarısız.** `SyncManagerTest` 8 teste çıktı: kota alma ve çevrimdışı kota sınırı, `DISCREPANCY` durumu ve uyuşmazlık listesi, sayım düzeltmesi.
- **`:app:assembleDebug`** tamamlandı. Room şeması v3'e otomatik geçişle yükseldi (`app/schemas/.../3.json`). Emülatörde v2 verisi olan uygulamanın üzerine kurulumda eski kayıtlar korundu.
- **Emülatör (`Medium_Phone`) + PostgreSQL uçtan uca** (ekran görüntüleri `docs/ekran/`):
  1. Giriş 30; 3 aktif cihaz, eşik 60. Telefona kota 8, rezerv 6 verildi.
  2. Çevrimdışı: satış 6 kabul edildi. Satış 5 telefonda engellendi (`Kotanız yetmez (kalan 2)`). Fiziksel çıkış 9 kaydedildi.
  3. İkinci cihaz (API) serbest stoktan 8+8+6 sattı. Telefonun kotasına giren 1 adet `REJECTED` oldu.
  4. İnternet açıldı: satış 6 `ACCEPTED`. Fiziksel 9 → `DISCREPANCY`, "Kayıtlarda 7 adet eksik", stok 0.
  5. Sayım 3: stok 3, `COUNT` +3 hareketi, uyuşmazlık `RESOLVED`.
- Geliştirme veritabanları (yerel PostgreSQL `stockflow` ve `server/stockflow.db`) yeni şema için sıfırlandı.
- **Henüz:** `lintDebug` ve fiziksel telefon denemesi yapılmadı.

# Önceki doğrulamalar

## 1 Kasım ekleri

- PostgreSQL 17.6 (taşınabilir kurulum) üzerinde sunucu testleri: **10 test, 0 başarısız.** Aynı testler SQLite'ta da geçiyor.
- Sunucu `run-postgres.ps1` ile PostgreSQL üzerinde çalıştı; emülatörde demo senaryosu (giriş 100 → çevrimdışı 20 ve 50 çıkış → ikinci cihaz 70 → internet gelince 20 onay, 50 ret, merkezi stok 10) kaydedildi: `sunum/stockflow-demo-kisa.mp4`.

## 20 Ekim

## Başarılı kontroller

- `:app:assembleDebug` tamamlandı; `app-debug.apk` üretildi (Room/KSP kod üretimi dahil).
- `:app:testDebugUnitTest`: **21 test, 0 başarısız.**
  - `StockRulesTest` (7): stok kuralları.
  - `StockRepositoryTest` (9): gerçek Room veritabanında yerel davranış. 7 Ekim'de yazılmış, **ilk kez bugün çalıştırıldı ve geçti.**
  - `SyncManagerTest` (5): MockWebServer ile sahte sunucuya karşı senkronizasyon — kabul → `SYNCED`, ret → `REJECTED` + sebep, bağlantı yok → `PENDING` kalır, yanıt kaybında aynı hareket aynı kimlikle yeniden gönderilir, gönderim sırasında düzenlenen ürün `PENDING` kalır.
- `server`: `pytest` **10 test, 0 başarısız** (SQLite). Kapsam: giriş/çıkış, aynı hareketin iki kez gelmesi, aynı kimlik farklı içerik → 409, yetersiz stokta ret ve kaydın saklanması, sıfıra inme, iki cihaz çatışması, 8 paralel çıkışta stokun negatife düşmemesi, geçersiz miktar, bilinmeyen ürün, eski ürün düzenlemesinin yenisini ezmemesi.
- Gerçek sunucu (`uvicorn`) + curl: aynı hareket iki kez → ikinci yanıt `replayed: true`, stok bir kez değişti.
- Emülatör (`Medium_Phone`, API 36) uçtan uca:
  1. Eski sürümün (DB v1) verileri v2'ye otomatik geçişte korundu; uygulama açılınca bekleyen 3 hareket sunucuya gitti ve onaylandı.
  2. Uçak modunda 600 çıkış → cihaz 300, `Senkronizasyon bekliyor`.
  3. Bu sırada ikinci cihaz rolüyle sunucuya doğrudan 500 çıkış (sunucu 900 → 400).
  4. Uçak modu kapatılınca WorkManager hareketi kendiliğinden gönderdi; sunucu reddetti. Telefonda `Reddedildi: Sunucuda yetersiz stok.`, sunucu stoğu 400, cihaz/sunucu farkı uyarısı göründü.

## Çözülen ortam sorunu

Room testleri önceki denemelerde `UnsatisfiedLinkError: no conscrypt_openjdk_jni-wındows-x86_64` ile düşüyordu. Sebep: Türkçe sistem dilinde `"Windows".lowercase()` sonucu noktasız `ı` içeriyor. Test JVM'i `-Duser.language=en` ile çalıştırılıyor (`app/build.gradle.kts`).

## Henüz doğrulanmayanlar

- `:app:lintDebug` çalıştırılmadı.
- Fiziksel telefon (LAN IP ile) denenmedi.
- Kullanıcı girişi ve sunucudan veri çekme yok (bkz. README → Sonraki adım).
