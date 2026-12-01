package com.smartparking.app

import android.os.Bundle
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView

/**
 * Custom CaptureActivity for ZXing to enforce portrait orientation and custom layout.
 */
class CustomScannerActivity : CaptureActivity() {
    override fun initializeContent(): DecoratedBarcodeView {
        setContentView(R.layout.activity_custom_scanner)
        return findViewById(R.id.zxing_barcode_scanner)
    }
}
