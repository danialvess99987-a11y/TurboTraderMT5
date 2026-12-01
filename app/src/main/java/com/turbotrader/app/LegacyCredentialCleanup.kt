package com.turbotrader.app

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore

/** Upgrade migration: delete only the retired advisor's encrypted credentials and key. */
object LegacyCredentialCleanup {
    @Synchronized fun run(context:Context){
        try{AtomicFile(File(context.noBackupFilesDir,"gpt_gateway_encrypted")).delete()}catch(_:Exception){}
        try{KeyStore.getInstance("AndroidKeyStore").apply{load(null);deleteEntry("turbo_gpt_gateway_v1")}}catch(_:Exception){}
    }
}
