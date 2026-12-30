# CR3 挑片橋接 (CR3Bridge) v2.0

專為 **Android 平板（小米平板 / HyperOS）** 打造的 Canon `.CR3` 超高速挑片、離線 AI 智慧分析、無損匯出 JPG 與 Adobe Lightroom Mobile 直傳工具。

## 主要功能

- **零複製直讀 `.CR3`**：透過 USB-C 讀卡機（SAF）直接解析 Canon CR3 的 ISOBMFF 結構，O(1) 跳過龐大 `mdat`，秒開內嵌預覽與全尺寸 Track-1 JPEG。
- **大圖 ±2 張預載快取（v2.0）**：獨立大圖 `LruCache` 搭配背景預載相鄰照片，連拍左右切換零延遲秒切。
- **縮圖去重與低優先權 EXIF 預讀（v2.0）**：避免重複解碼與搶佔讀卡機 I/O。
- **一鍵無損匯出全尺寸 JPG 到相簿（v2.0）**：直接抽出 CR3 內嵌最高解析度 JPEG，不重壓縮寫入 `Pictures/CR3Bridge`，解決 Android／小米相簿打不開 `.CR3` 的問題。
- **A/B 並排同步放大對比（v2.0）**：橫向並排比較兩張照片，支援同步縮放／平移檢查眼部合焦。
- **即時直方圖與過曝／死黑警示（v2.0）**：大圖即時顯示 256-bin 亮度直方圖與高光過曝／暗部死黑比例，並可切換斑馬紋警示疊層。
- **離線 AI 智慧挑片＋結果持久化（v2.0）**：內建 Google ML Kit 人臉偵測＋Tenengrad 銳利度＋dHash 連拍分組，分析結果自動存檔，重開記憶卡立即還原。
- **自動跳下一張（Auto-Advance）＆多條件排序（v2.0）**：支援依檔名、拍攝時間、AI 分數、星等排序。
- **完整鍵鼠支援＆滑鼠側鍵自訂（v2.0）**：縮圖與大圖皆攔截滑鼠右鍵／中鍵／側鍵，並可自訂側鍵功能（上下張、勾選並跳下一張、5★ 勾選並跳下一張、縮放切換）。
- **批次效能與生命週期防護（v2.0）**：批次 `SharedPreferences` 寫入、過期 `ContentProvider` 條目自動清理、對話框生命週期安全檢查。

## 建置方式

環境需求：JDK 17、Android SDK (`compileSdk 35`, `build-tools 35.0.0`)。

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

建置完成後會輸出已簽署 APK 至 `dist\CR3Bridge.apk`。
