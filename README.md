# RawBridge v5.0

專為 **Android 平板（小米平板 / HyperOS）** 打造的全品牌相機 RAW 極速挑片、離線 AI 智慧分析、無損匯出 JPG 與 Adobe Lightroom Mobile 直傳工具。

（保留原 `applicationId = com.cr3bridge.app`，既有裝置可直接覆蓋升級並保留 SQLite 評分與 AI 紀錄。）

## v5.0 精密中性灰視覺重設計與 6 項錯誤修正
- **Leica / Capture One 精密中性灰設計**：
  - 全面移除暖黃琥珀偏色（純中性炭黑 `#0B0B0C` / `#141416`，**零色偏不干擾白平衡與膚色判斷**）。
  - 全面移除裝飾性 Emoji 與舊版襯線體，改採銳利 `2–4dp` 微圓角、單一徠卡紅點品牌標誌（`#E03125`）、純白主按鈕與全套 `<ripple>` 按壓回饋。
  - 重新繪製消光黑精密鏡頭圖示（`ic_launcher.xml`）與中性純白直方圖。
  - 頂部工具列改為橫向可捲動配置，直向平板也不會擠爆或裁切。
- **6 項功能問題修正**：
  - 全面補齊「勾選 ↔ 淘汰」互斥（縮圖鈕、右鍵、Shift 連選、全選、A/B 對比、側鍵、自動選推薦）。
  - 縮圖牆與底部膠捲條同步反映手動旋轉角度（`[` / `]`）。
  - 手動旋轉後仍可正常執行並顯示人臉框與人眼十字準星。
  - `1:1 原圖`（`8192px`）改用獨立生命週期管理（`current1to1Bitmap`），不再擠掉 `loupeCache` 內的相鄰預載。

## v4.1 對焦與人臉辨識大修正
- **真正相機級 Laplacian 對焦峰值**：改用 5 點二階微分 Laplacian（最高 `3600px` 原圖直算、取消強制 4.5% 配額、加入 4 鄰域連續性抗高 ISO 雜訊），失焦照片不再假亮綠邊；`F` 鍵支援 **關 → 標準 → 高靈敏** 切換。
- **1:1 原尺寸驗焦（`V` 鍵）**：大圖新增「1:1 原圖」切換，最高解碼至 `8192px`（Canon R7 完整 `6960×4640`），放大上限提升至 `10.0x`，右上角即時顯示真實解碼像素尺寸。
- **ML Kit 人眼關鍵點與即時偵測強化**：改抓真實 `LEFT_EYE`/`RIGHT_EYE` 關鍵點（畫出十字準星）、升級至 `1280px` + `minFaceSize=0.025f` + `FAST` 側臉/遠臉備援；大圖按 `Z` 或開「人臉框」時，若該張還沒跑過 AI 會**即時單張偵測**並自動存回 SQLite。
- **ProGuard/R8 保護強化**：補齊 `mlkit_vision_face`、`mlkit_common`、`ComponentRegistrar` 保留規則，避免 R8 影響離線模型載入。

## 支援格式（全品牌 RAW）
- **Canon**：`.CR3`、`.CR2`
- **Sony**：`.ARW`
- **Nikon**：`.NEF`、`.NRW`
- **Fujifilm**：`.RAF`
- **Leica / Ricoh / Adobe / 手機 RAW**：`.DNG`
- **Olympus / OM System**：`.ORF`
- **Panasonic**：`.RW2`
- **標準影像**：`.JPG` / `.JPEG`、`.HIF` / `.HEIF` / `.HEIC`

## v4.0 全新功能
- **正式更名為 `RawBridge`**（相簿預設匯出資料夾同步改為 `Pictures/RawBridge`）。
- **多人合照人眼輪流放大 + 人臉框疊層**：AI 儲存最多 12 張主要人臉眼線座標，大圖連按 `Z`（或中鍵）依序放大 **臉 1 → 臉 2 → … → 1.0x**；工具列可開啟淡色「人臉框」與睜眼分數。
- **三態標旗（保留／淘汰 `X`）＋隱藏淘汰**：`X` 鍵標記淘汰（卡片變暗＋紅標），支援篩選「✕ 淘汰」與一鍵「隱藏淘汰」。
- **大圖底部迷你膠捲條（Filmstrip）**：可收合的橫向縮圖列（滑動視窗 ±12 張），含勾選／淘汰圓點，點擊直跳該張。
- **3 執行緒平行 JPG 匯出＋自訂場次資料夾**：匯出時可填寫場次資料夾（存入 `Pictures/RawBridge/<場次>`），自動保留手動旋轉方向。
- **進階複選篩選**：依「格式（RAW / JPG）」、「送出狀態」、「相機型號」、「鏡頭」組合篩選。
- **大圖快速旋轉（`[` / `]`）與黑白構圖預覽（`B`）**：不改動原檔即可旋轉檢視與即時黑白構圖檢查。

## 既有核心亮點（v2.0 – v3.2）
- O(1) 多品牌 RAW 內嵌預覽解析（`Cr3Parser` 單次整塊 `moov`、`TiffRawParser` SubIFD / `JpgFromRaw` / RAF APP1）。
- SQLite WAL 模式＋非同步寫入＋EXIF 偏移量快取、`RGB_565` 縮圖＋200 MB 磁碟快取。
- 連拍折疊分組（長按直接 A/B 對比）、RAW+JPG 自動合併、多核心對焦峰值（`F`）與過曝斑馬紋（`O`）、`Shift` 區間連選。
- R8 混淆瘦身與資源壓縮（APK 約 13.6 MB）。

## 建置方式

環境需求：JDK 17、Android SDK (`compileSdk 35`, `build-tools 35.0.0`)。

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

建置完成後會輸出已簽署 APK 至 `dist\RawBridge.apk`。
