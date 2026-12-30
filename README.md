# CR3 挑片橋接 (CR3Bridge) v2.1

專為 **Android 平板（小米平板 / HyperOS）** 打造的 Canon `.CR3`（同時支援 `.CR2` / `.JPG` / `.HIF`）超高速挑片、離線 AI 智慧分析、無損匯出 JPG 與 Adobe Lightroom Mobile 直傳工具。

## 主要功能

- **多格式與深層資料夾支援（v2.1）**：除了 Canon `.CR3` 零複製 O(1) 直讀外，也支援 `.CR2`、`.JPG/.JPEG`、`.HIF/.HEIF`；掃描深度放寬至 5 層子資料夾。
- **無損匯出 JPG（v2.1 強化）**：直接抽出 `.CR3` 內嵌最高畫質 Track-1 JPEG 寫入 `Pictures/CR3Bridge`，**支援中途取消、同名自動防重複跳過，並自動補寫遺失的 EXIF 直拍旋轉資訊（零重壓縮）**。
- **A/B 並排同步放大對比（v2.1 強化）**：雙欄同步縮放／平移檢查眼部合焦，底部即時顯示 EXIF＋AI 銳利度與閉眼警示，並支援完整鍵盤快捷鍵（`Tab` 切換 A/B、`←/→`、`Q/W`、`E/R`、`Space` 選取、`0–5` 打星、`Z` 縮放、`S` 同步）。
- **深夜暗房風格進度對話框（v2.1）**：取代舊版系統 `ProgressDialog`，統一黑金介面風格並支援即時取消。
- **局部縮圖刷新（v2.1）**：單張勾選、評分或縮圖載入完成時只更新該卡片 View，大幅減少大量照片快速捲動時的整頁閃爍。
- **全尺寸過曝斑馬紋（v2.1）**：將過曝疊層上限提升至 `3200px`，放大檢查準焦不降質，並在直方圖標註 `(預覽)`。
- **歷史紀錄清理（v2.1）**：可在送出對話框一鍵清除舊的評分／AI 快取紀錄，避免 `SharedPreferences` 長期膨脹。
- **v2.0 既有核心功能**：大圖 ±2 預載快取、低優先權獨立 EXIF 預讀、AI 智慧挑片結果持久化、自動跳下一張（Auto-Advance）、多條件排序（檔名／時間／AI 分數／星等）、App 內自訂滑鼠側鍵。

## 建置方式

環境需求：JDK 17、Android SDK (`compileSdk 35`, `build-tools 35.0.0`)。

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

建置完成後會輸出已簽署 APK 至 `dist\CR3Bridge.apk`。
