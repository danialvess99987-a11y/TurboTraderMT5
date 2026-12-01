package com.turbotrader.app
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

data class GptGatewayConfig(val endpoint:String,val token:String)
object GptGatewayStore {
    private const val ALIAS="turbo_gpt_gateway_v1"
    private fun key():SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }
    private fun file(ctx:Context)=File(ctx.noBackupFilesDir,"gpt_gateway_encrypted")
    @Synchronized fun save(ctx:Context,cfg:GptGatewayConfig):Boolean = try {
        require(GptResearchPolicy.gatewayUrl(cfg.endpoint)!=null && GptResearchPolicy.validToken(cfg.token))
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        val encrypted=cipher.doFinal(JSONObject().put("endpoint",cfg.endpoint).put("token",cfg.token).toString().toByteArray(Charsets.UTF_8))
        val af=android.util.AtomicFile(file(ctx))
        val stream=af.startWrite()
        try {
            stream.write((Base64.encodeToString(cipher.iv,Base64.NO_WRAP)+"\n"+Base64.encodeToString(encrypted,Base64.NO_WRAP)).toByteArray())
            af.finishWrite(stream)
        } catch(e:Exception){af.failWrite(stream);throw e}
        true
    } catch(_:Exception){false}
    @Synchronized fun load(ctx:Context):GptGatewayConfig? = try {
        val f=file(ctx)
        if(!f.exists() || f.length()>8192) null else {
            val parts=f.readLines()
            require(parts.size==2)
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)))
            val json=JSONObject(String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),Charsets.UTF_8))
            GptGatewayConfig(json.getString("endpoint"),json.getString("token")).takeIf {
                GptResearchPolicy.gatewayUrl(it.endpoint)!=null && GptResearchPolicy.validToken(it.token)
            }
        }
    } catch(_:Exception){null}
    @Synchronized fun clear(ctx:Context){android.util.AtomicFile(file(ctx)).delete()}
}
