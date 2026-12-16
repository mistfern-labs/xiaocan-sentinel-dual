package com.xiaocan.sentinel.dual;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;

final class CloudSecret {
    private static final String ALIAS="sentinel.cloud.read.v1";
    private static synchronized SecretKey key() throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey)store.getKey(ALIAS,null);
        KeyGenerator generator=KeyGenerator.getInstance("AES","AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());
        return generator.generateKey();
    }
    static String transform(String value,String origin,boolean encrypt) throws Exception {
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        String[] parts=value.split(":",2);
        if (encrypt) cipher.init(Cipher.ENCRYPT_MODE,key());
        else cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(parts[0],2)));
        cipher.updateAAD(origin.getBytes(StandardCharsets.UTF_8));
        if (!encrypt) return new String(cipher.doFinal(Base64.decode(parts[1],2)),StandardCharsets.UTF_8);
        return Base64.encodeToString(cipher.getIV(),2)+":"+Base64.encodeToString(
                cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)),2);
    }
}
