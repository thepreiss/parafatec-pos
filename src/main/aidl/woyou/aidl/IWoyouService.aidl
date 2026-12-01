package woyou.aidl;

import android.graphics.Bitmap;
import woyou.aidl.ICallback;

interface IWoyouService {
    void updateFirmware();
    int getFirmwareStatus();
    String getServiceVersion();
    void printerInit(in ICallback callback);
    void printerSelfChecking(in ICallback callback);
    String getPrinterSerialNo();
    String getPrinterVersion();
    String getPrinterModal();
    void getPrinterWeight(in ICallback callback);
    void lineFeed(int n, in ICallback callback);
    void setFontSize(float fontSize, in ICallback callback);
    void printText(String text, in ICallback callback);
    void printTextWithFont(String text, String typename, float fontsize, in ICallback callback);
    void printColumnsText(in String[] colsText, in int[] colsWidth, in int[] colsAlign, in ICallback callback);
    void setAlignment(int alignment, in ICallback callback);
    void setFontName(String typeface, in ICallback callback);
    void setFontSizeWithFont(float fontSize, in ICallback callback);
    void printBarCode(String data, int symbology, int height, int width, int textposition, in ICallback callback);
    void printQRCode(String data, int modulesize, int errorlevel, in ICallback callback);
    void printBitmap(in Bitmap bitmap, in ICallback callback);
    void printBitmapCustom(in Bitmap bitmap, int type, in ICallback callback);
    void printRawData(in byte[] data, in ICallback callback);
    void sendRAWData(in byte[] data, in ICallback callback);
    void printerStatusStartListener(in ICallback callback);
    void printerStatusStopListener();
    int updatePrinterState();
}
