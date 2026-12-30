# CR3 挑片橋接 (CR3Bridge) v3.2

專為 **Android 平板（小米平板 / HyperOS）** 打造的全品牌相機 RAW 超高速挑片、離線 AI 智慧分析、無損匯出 JPG 與 Adobe Lightroom Mobile 直傳工具。

## 支援格式（v3.2 全品牌 RAW）
- **Canon**：`.CR3`、`.CR2`
- **Sony**：`.ARW`
- **Nikon**：`.NEF`、`.NRW`
- **Fujifilm**：`.RAF`
- **Leica / Ricoh / Adobe / 手機 RAW**：`.DNG`
- **Olympus / OM System**：`.ORF`
- **Panasonic**：`.RW2`
- **標準影像**：`.JPG` / `.JPEG`、`.HIF` / `.HEIF` / `.HEIC`

## 主要功能

- **O(1) 全品牌 RAW 內嵌預覽解析（v3.2）**：新增純 Java `TiffRawParser`（支援 TIFF/SubIFDs、`JpgFromRaw` 與 Fujifilm `.RAF` APP1 EXIF），不依賴系統相簿即可秒速瀏覽與無損抽出內嵌 JPG，並以正確 MIME type 零複製直送 Lightroom Mobile。

- **極速管線優化（v3.1）**：
  - `Cr3Parser` 單次整塊讀取 `moov` 盒並在記憶體內解析，大幅減少 USB-C SAF 系統呼叫。
  - 縮圖改用 `RGB_565` 解碼與磁碟讀取，記憶體減半、快取可多放 2 倍縮圖，且磁碟寫入移至獨立低優先權佇列。
  - **SQLite WAL 模式 + `PRAGMA synchronous = NORMAL` + 非同步寫入佇列**，勾選／評分零卡頓；並快取 EXIF 與預覽/全尺寸 JPEG 偏移量（`meta_json`），重開記憶卡跳過重新解析。
  - **對焦峰值（Focus Peaking）與過曝斑馬紋** 全面改用整塊 `getPixels/setPixels` + 多核心水平分帶平行運算（峰值再加 stride-2 自適應門檻）。
  - 放大檢視快取擴增至最高 256 MB、方向感知雙執行緒 `±3` 預載，縮圖執行緒依 CPU 核心自動擴展至 4–8 執行緒。
  - 離線 AI 智慧挑片改用 `768px` 解碼並擴展至最多 6 執行緒平行分析。
- **人眼智慧自動放大（v3.0）**：離線 AI 分析自動記錄主體人臉眼線正規化座標，大圖或 A/B 對比按下 `Z` / 滑鼠中鍵可一鍵 2.5x 對準眼睛檢查合焦。
- **連拍折疊分組（v3.0）**：提供「📚 連拍折疊」切換，將每組連拍折疊成第 1 名優選代表（顯示 `📚 1/N` 徽章）；點擊展開/收合，長按直接進入該組前兩名 A/B 並排對比。
- **磁碟縮圖 LRU 快取（v3.0）**：上限 200 MB 的磁碟縮圖快取（`cacheDir/thumbs/`），重開同一張記憶卡幾乎秒開縮圖；可在送出視窗查看容量並一鍵清除。
- **RAW + JPG 同名自動合併（v3.0）**：同資料夾內同名 `.CR3/.CR2` 與 `.JPG` 自動合併成單張卡片並顯示 `+JPG` 徽章；送出 LR 時傳送 RAW，匯出相簿 JPG 時直接無損複製現成 JPG。
- **對焦峰值（Focus Peaking）（v3.0）**：大圖工具列新增「對焦峰值」（快捷鍵 `F`），以自適應 Sobel 邊緣偵測亮綠標記準焦輪廓（與 `O` 過曝斑馬紋互斥顯示）。
- **Shift 區間連選（v3.0）**：縮圖頁支援 `Shift + 點擊`、右鍵或 `Shift + Space` 快速連選一段區間照片。
- **SQLite 資料持久化（v3.0）**：將每張照片的評分、勾選、已送 LR、已存 JPG 與 AI 分析快取從 `SharedPreferences` 遷移至內建 `SQLiteOpenHelper`（自動一次遷移舊紀錄，萬張照片也不拖慢啟動）。
- **R8 混淆瘦身與資源壓縮（v3.0）**：Release 建置啟用 `isMinifyEnabled = true` 與 `isShrinkResources = true`，搭配 `app/proguard-rules.pro` 保護 ML Kit 與自訂 View。
- **既有核心功能（v2.0–v2.1）**：多格式支援、無損 Track-1 JPEG 匯出（支援取消與防重複＋EXIF 旋轉補寫）、A/B 並排同步縮放與完整鍵盤操控、大圖 ±2 預載快取、深夜暗房進度對話框、自訂滑鼠側鍵。

## 建置方式

環境需求：JDK 17、Android SDK (`compileSdk 35`, `build-tools 35.0.0`)。

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

建置完成後會輸出已簽署 APK 至 `dist\CR3Bridge.apk`。
