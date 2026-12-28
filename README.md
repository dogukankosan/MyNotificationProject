# İşler (MyNotification)

Tek kişilik, internetsiz de çalışan iş takip ve hatırlatma uygulaması.
Android (Kotlin, Compose, SQLCipher) + .NET 10 API + SQL Server 2025. Arayüz yalnızca Türkçe.

![Bekleyen işler, hızlı giriş ve koyu tema](docs/ekran-goruntuleri.png)

## Özellikler

- **Hızlı giriş:** "Yarın 14:30 markete uğra" yazınca saati kendisi bulur. Sesle de yazılabilir.
- **Hatırlatma:** Ekran kilitliyken de alarm çalar, ertelenebilir.
- **İnternetsiz çalışma:** Kayıtlar telefonda durur, bağlantı gelince sunucuyla eşitlenir.
- **Ekler:** Fotoğraf çekme, galeriden veya dosyalardan ekleme (en fazla 25 MB).
- **Paylaşım ve widget:** Başka uygulamalardan metin veya dosya paylaşarak iş eklenir, ana ekrana widget konur.
- **Arama ve listeler:** Bekleyen, geciken ve biten işler; Türkçe harflere duyarsız arama.
- **Güvenlik:** 4 haneli uygulama şifresi, telefonda ve sunucuda şifreli kayıt.
- **Uygulama içi güncelleme:** Yeni sürüm kendi sunucundan iner, kayıtlar korunur.
- **Tema:** Açık, koyu veya sistem.

| Klasör | İçerik |
|---|---|
| `mobile/` | Android uygulaması |
| `server/` | `Business` (kurallar, şifreleme), `Data` (Dapper), `Api`, `Tests` |
| `database/` | SQL betikleri. `02_schema.sql` API tarafından otomatik çalıştırılır |
| `shared/` | API ve telefonun ortak iş kuralı testleri |
| `paket-hazirla.ps1` | Hosting paketini ve APK'yı tek seferde hazırlar |

**Bu depoda şifre veya anahtar yoktur.** Hepsi ilk kurulumda bilgisayarında üretilir.

## Kurulum

Gerekenler: .NET 10 SDK, JDK 21+, Android SDK 37. Hosting: Windows/IIS, .NET 10, MSSQL.

1. Hosting panelinden boş bir veritabanı ve kullanıcı aç. Collation seçilebiliyorsa `Turkish_100_CI_AS`; başkası da çalışır.
2. PowerShell'de çalıştır, veritabanı bilgilerini gir:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\paket-hazirla.ps1
   ```
3. `cikti\hosting-paketi.zip` içindekileri siteye yükle, SSL'i aç. Tablolar ilk açılışta kendiliğinden kurulur.
4. `https://alanadi/health` sayfasında "Çalışıyor" yazmalı. Yazmıyorsa sayfa neyin eksik olduğunu söyler.
5. `cikti\isler.apk` dosyasını telefona kur. Ayarlar'a site adresini ve `gizli\telefon-anahtari.txt` içindeki anahtarı gir.

### Yedeklenmesi şart olanlar

| Dosya | Kaybolursa |
|---|---|
| `gizli\` klasörü | Sunucudaki kayıtlar bir daha **okunamaz** |
| `mobile\release.jks`, `mobile\keystore.properties` | Yeni sürüm eskisinin üstüne kurulamaz |

Hosting yedeği veritabanıyla birlikte `attachments` klasörünü de kapsamalı.

## Yeni sürüm yayınlama

1. `mobile/app/build.gradle.kts` içinde `versionCode` ve `versionName` değerlerini artır.
2. `.\paket-hazirla.ps1 -Notes "Neler değişti"`
3. Siteye önce `app_offline.htm` adında boş bir dosya koy, zip içindekileri üstüne yükle, `app_offline.htm` dosyasını sil.
   `attachments` klasörünü silme.

Uygulama yeni sürümü açılışta görür ve "güncelle" düğmesi çıkarır; kayıtlar yerinde kalır.

Uyumluluk kuralları: API'de var olan alanlar kaldırılmaz, yalnızca yeni alan eklenir. Telefonda tablo değişirse
`AppDatabase` sürümü artırılır ve Room migration yazılır. `02_schema.sql` veri silmeden tekrar çalışabilir kalır.

## Güvenlik

- Başlık, not ve dosya adları ile ekler sunucuda AES-256-GCM ile şifrelidir; anahtar yalnızca API ayarındadır.
  Tarihler, durum ve dosya boyutu, indeks ve senkron için açık tutulur.
- Telefonda veritabanı SQLCipher ile şifrelidir, anahtarı Android Keystore korur.
- Uygulama 4 haneli şifreyle açılır (ilk şifre `1234`, Ayarlar'dan değiştirilir). Şifrenin yalnızca tuzlu PBKDF2 özeti telefondaki
  şifreli veritabanında durur; 5 yanlış denemeden sonra bekleme süresi başlar. Yeni iş ekleme ve çalan alarm şifre istemez.
- API her istekte 256 bit anahtar ister; veritabanında yalnızca özeti durur. IP başına istek sınırı vardır.
- Uygulama internet adreslerinde yalnızca `https` kabul eder.

Anahtarı iptal etmek için: `UPDATE dbo.ApiKey SET RevokedAtUtc = SYSUTCDATETIME()`, sonra yenisi için `04_create_api_key.sql`.

## Hata kayıtları

API'nin reddettiği ve hata verdiği istekler `dbo.ErrorLog` tablosuna yazılır. Başlık, not, dosya adı ve anahtar yazılmaz;
30 günden eski kayıtlar yeni kayıt geldikçe silinir. Veritabanına ulaşılamıyorsa sebep `/health` sayfasında görünür.

```sql
SELECT TOP (100) TurkeyTime, StatusCode, Method, Path, Message, Exception FROM dbo.ErrorLog ORDER BY Id DESC;
```

## Geliştirme

```powershell
dotnet user-secrets set ConnectionStrings:Default "..." --project server\src\MyNotification.Api
dotnet user-secrets set Encryption:Key "<32 bayt base64>" --project server\src\MyNotification.Api
dotnet run --project server\src\MyNotification.Api
```

Testler: `cd server; dotnet test` ve `cd mobile; .\gradlew.bat testDebugUnitTest`. API testleri `.\SQL2025` üzerinde
geçici bir veritabanı açıp siler.
