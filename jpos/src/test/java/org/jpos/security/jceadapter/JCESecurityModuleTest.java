/*
 * jPOS Project [http://jpos.org]
 * Copyright (C) 2000-2026 jPOS Software SRL
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.jpos.security.jceadapter;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.HashMap;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

import static org.apache.commons.lang3.JavaVersion.JAVA_14;
import static org.apache.commons.lang3.SystemUtils.isJavaVersionAtMost;

import javax.crypto.spec.SecretKeySpec;

import org.javatuples.Pair;
import org.jpos.core.Configuration;
import org.jpos.core.ConfigurationException;
import org.jpos.core.SimpleConfiguration;
import org.jpos.core.SubConfiguration;
import org.jpos.iso.ISOUtil;
import org.jpos.security.ARPCMethod;
import org.jpos.security.CipherMode;
import org.jpos.security.EMVCAPublicKey;
import org.jpos.security.EMVCDAResult;
import org.jpos.security.EMVDerivedKey;
import org.jpos.security.EMVICCPublicKey;
import org.jpos.security.EMVIssuerPublicKey;
import org.jpos.security.EncryptedPIN;
import org.jpos.security.KeyScheme;
import org.jpos.security.MKDMethod;
import org.jpos.security.PaddingMethod;
import org.jpos.security.SKDMethod;
import org.jpos.security.SMAdapter;
import org.jpos.security.SMException;
import org.jpos.security.SecureDESKey;
import org.jpos.util.Logger;
import org.jpos.util.LogEvent;
import org.jpos.util.LogListener;
import java.io.File;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

public class JCESecurityModuleTest {

    static JCESecurityModule jcesecmod;

    /**
     * Encrypted under standard LMK test key: keytype 001 ZMK (variant 0, scheme U)
     * Clear key value: 4 times 12345678
     */
    static SecureDESKey zpk = new SecureDESKey(SMAdapter.LENGTH_DES3_2KEY
          ,SMAdapter.TYPE_ZPK+":0U","34E2FC8EAD7CD07BFA2B7ED5FE4D8212", "6FB1C8");

    /**
     * Encrypted under standard LMK test key: keytype 002 TPK (variant 0, scheme U)
     * Clear key value: 4 times 12345678
     */
    static SecureDESKey tpk = new SecureDESKey(SMAdapter.LENGTH_DES3_2KEY
          ,SMAdapter.TYPE_TPK+":0U","E9F05D2F2DB8A8579CA3E806B35E336F", "6FB1C8");

    /**
     * Encrypted under standard LMK test key: keytype 002 PVK (variant 0, scheme Z)
     * Clear key value: 2 times 12345678
     */
    static SecureDESKey pvkA = new SecureDESKey(SMAdapter.LENGTH_DES
          ,SMAdapter.TYPE_PVK+":0Z","141E1DA3D2D7F3F4", "6FB1C8");

    /**
     * Encrypted under standard LMK test key: keytype 002 PVK (variant 0, scheme Z)
     * Clear key value: 2 times 12345678
     */
    static SecureDESKey pvkB = new SecureDESKey(SMAdapter.LENGTH_DES
          ,SMAdapter.TYPE_PVK+":0Z","141E1DA3D2D7F3F4", "6FB1C8");

    /**
     * Encrypted under standard LMK test key: keytype 402 CVK (variant 4, scheme U)
     * Clear key value: 4 times 12345678
     */
    static SecureDESKey cvk = new SecureDESKey(SMAdapter.LENGTH_DES3_2KEY
          ,SMAdapter.TYPE_CVK+":4U","479D751977AA598CB481F548226DBF2B", "6FB1C8");

    /**
     * Encrypted under standard LMK test key: keytype 402 CVK (variant 4, scheme Z)
     * Clear key value: 2 times 12345678
     */
    static SecureDESKey cvkA = new SecureDESKey(SMAdapter.LENGTH_DES
          ,SMAdapter.TYPE_CVK+":4Z","56FBB74CDEAD6949", "6FB1C8");

    /**
     * Encrypted under standard LMK test key: keytype 402 CVK (variant 4, scheme Z)
     * Clear key value: 2 times 87654321
     */
    static SecureDESKey cvkB = new SecureDESKey(SMAdapter.LENGTH_DES
          ,SMAdapter.TYPE_CVK+":4Z","69E636CF27A47EEE", "AAB151");

    /**
     * Encrypted under standard LMK test key: keytype 109 MK-AC (variant 1, scheme U)
     * Clear key value: 4 times 12345678
     */
    static SecureDESKey imkac = new SecureDESKey(SMAdapter.LENGTH_DES3_2KEY
          ,SMAdapter.TYPE_MK_AC+":1U","0D39A43C864D1B40F33998B80BB02C95", "6FB1C8");

    /**
     * Encrypted under standard LMK test key: keytype 702 MK-SMI (variant 2, scheme U)
     * Clear key value: 4 times 12345678
     */
    static SecureDESKey imksmi = new SecureDESKey(SMAdapter.LENGTH_DES3_2KEY
          ,SMAdapter.TYPE_MK_SMI+":2U","E86D8A2FC81DEC4E91F9FE76EDAF3C3B", "6FB1C8");

    /**
     * Encrypted under standard LMK test key: keytype 703 MK-SMC (variant 3, scheme U)
     * Clear key value: 4 times 12345678
     */
    static SecureDESKey imksmc = new SecureDESKey(SMAdapter.LENGTH_DES3_2KEY
          ,SMAdapter.TYPE_MK_SMC+":3U","9ED29EDD0BA8B771106EB77D819F7394", "6FB1C8");

    /**
     * Encrypted under standard LMK test key: keytype 709 MK-CVC3 (variant 7, scheme U)
     * Clear key value: 4 times 12345678
     */
    static SecureDESKey imkcvc3 = new SecureDESKey(SMAdapter.LENGTH_DES3_2KEY
          ,SMAdapter.TYPE_MK_CVC3+":7U","DBD2D13CCA57AAAF3E477E0646EF10C9", "6FB1C8");

    /**
     * Encrypted under standard LMK test key: keytype 00B DEK (variant 0, scheme U)
     * Clear key value: 4 times 12345678
     */
    static SecureDESKey dek = new SecureDESKey(SMAdapter.LENGTH_DES3_2KEY
          ,SMAdapter.TYPE_DEK+":0U","AAD5E90B44EE630E3D76D6CEC1F4AA72" ,"6FB1C8");

    /**
     * Pin value 1234 for account number 1234567890123 encrypted
     * under LMK in internal pinblock format
     */
    static EncryptedPIN pinUnderLMK;

    /**
     * Pin value 1234 for account number 1234567890123 encrypted
     * under TPK in pinblock 01 format
     */
    static EncryptedPIN pinUnderTPK;

    /**
     * Pin value 1234 for account number 1234567890123456 encrypted
     * under ZPK in pinblock 01 format
     */
    static EncryptedPIN pinUnderZPK;

    /**
     * 16 digits account number
     */
    static final String accountNoA = "1234567890123456";

    /**
     * Card Sequence Number
     */
    static final String accountNoA_CSN = "00";
    
    /**
     * 19 digits account number
     */
    static final String accountNoB = "8901234567890123456";

    /**
     * Application Transaction Counter
     */
    static final byte[] atc01 = ISOUtil.hex2byte("0002");

    static final byte[] arqc01 = ISOUtil.hex2byte("4B07E35A87F27D2E");

    /**
     * APDU Header. Part of data for Secure Messaging MAC algorrithms
     */
    static final byte[] apdu01 = ISOUtil.hex2byte("8424000210");

    /**
     * Test Data 8 bytes.
     */
    static final byte[] testData01 = ISOUtil.hex2byte("0011223344556677");

    /**
     * Test Data 16 bytes.
     */
    static final byte[] testData02 = ISOUtil.hex2byte("00112233445566770011223344556677");

    private static final String PREFIX = "src/dist/cfg/";

    private static EMVTxnData etd;

    @BeforeAll
    public static void setUpClass() throws Exception {
      jcesecmod = new JCESecurityModule(PREFIX+"secret.lmk");
      pinUnderLMK = jcesecmod.encryptPIN("1234", "1234567890123");
      pinUnderTPK = jcesecmod.exportPINImpl(pinUnderLMK, tpk, SMAdapter.FORMAT01);
      pinUnderZPK  =  new EncryptedPIN("ABE38E29B58EA392", SMAdapter.FORMAT01, accountNoA);
      etd = new EMVTxnData();
    }

    static class EMVTxnData {
 
      Map<String, byte[]> dm;
 
      EMVTxnData() {
          dm = new HashMap<String, byte[]>();
          dm.put("AMMOUNT",           ISOUtil.hex2byte("000000010000"));
          dm.put("AMMOUNT_OTHER",     ISOUtil.hex2byte("000000001000"));
          dm.put("TERMINAL_COUNTRY",  ISOUtil.hex2byte("0840"));
          dm.put("TVR",               ISOUtil.hex2byte("0000001080"));
          dm.put("TERMINAL_CURRENCY", ISOUtil.hex2byte("0840"));
          dm.put("TXN_DATE",          ISOUtil.hex2byte("980704"));
          dm.put("TXN_TYPE", ISOUtil.hex2byte("00"));
          dm.put("UPN",      ISOUtil.hex2byte("11111111"));
          dm.put("AIP",      ISOUtil.hex2byte("5800"));
          dm.put("ATC",      ISOUtil.hex2byte("3456"));
          dm.put("CVR",      ISOUtil.hex2byte("A08003242000"));
      }

      byte[] getDataNoPad() {
          byte[] data = new byte[0];
          data = ISOUtil.concat(data, dm.get("AMMOUNT") );
          data = ISOUtil.concat(data, dm.get("AMMOUNT_OTHER") );
          data = ISOUtil.concat(data, dm.get("TERMINAL_COUNTRY") );
          data = ISOUtil.concat(data, dm.get("TVR") );
          data = ISOUtil.concat(data, dm.get("TERMINAL_CURRENCY") );
          data = ISOUtil.concat(data, dm.get("TXN_DATE") );
          data = ISOUtil.concat(data, dm.get("TXN_TYPE") );
          data = ISOUtil.concat(data, dm.get("UPN") );
          data = ISOUtil.concat(data, dm.get("AIP") );
          data = ISOUtil.concat(data, dm.get("ATC") );
          data = ISOUtil.concat(data, dm.get("CVR") );
          return data;
      }

      byte[] getDataPad80() {
          return paddingISO9797Method2(getDataNoPad());
      }

      byte[] getATC() {
          return dm.get("ATC");
      }

      byte[] getUPN() {
          return dm.get("UPN");
      }

    }

    /**
     * ISO/IEC 9797-1 padding method 2
     * @param d da to be padded
     * @return padded data
     */
    static byte[] paddingISO9797Method2(byte[] d) {
        //Padding - first byte 0x80 rest 0x00
        byte[] t = new byte[d.length - d.length%8 + 8];
        System.arraycopy(d, 0, t, 0, d.length);
        for (int i=d.length;i<t.length;i++)
          t[i] = (byte)(i==d.length?0x80:0x00);
        d = t;
        return d;
    }

    @Test
    public void testCalculateKeyCheckValueThrowsNullPointerException() throws Throwable {
        JCESecurityModule jCESecurityModule = new JCESecurityModule();
        try {
            jCESecurityModule.calculateKeyCheckValue(new SecretKeySpec("testString".getBytes(), "testJCESecurityModuleParam2"));
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"org.jpos.security.jceadapter.JCEHandler.encryptData(byte[], java.security.Key)\" because \"this.jceHandler\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testConstructor() throws Throwable {
        JCESecurityModule jCESecurityModule = new JCESecurityModule();
        assertNull(jCESecurityModule.getRealm(), "jCESecurityModule.getRealm()");
        assertNull(jCESecurityModule.getLogger(), "jCESecurityModule.getLogger()");
    }

    @Test
    public void testConstructorThrowsConfigurationException() throws Throwable {
        try {
            new JCESecurityModule(new SimpleConfiguration(), Logger.getLogger("."), "testJCESecurityModuleRealm");
            fail("Expected ConfigurationException to be thrown");
        } catch (ConfigurationException ex) {
            assertTrue(true, "Test completed without Exception");
            // dependencies on static and environment state led to removal of 4
            // assertions
        }
    }

    @Test
    public void testConstructorThrowsConfigurationException1() throws Throwable {
        Configuration cfg = new SimpleConfiguration();
        try {
            new JCESecurityModule(cfg, new Logger(), "testJCESecurityModuleRealm");
            fail("Expected ConfigurationException to be thrown");
        } catch (ConfigurationException ex) {
            // expected
        }
    }

    @Test
    public void testConstructorThrowsNullPointerException() throws Throwable {
        try {
            new JCESecurityModule(null);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            assertNull(ex.getMessage(), "ex.getMessage()");
        }
    }

    @Test
    public void testConstructorThrowsNullPointerException1() throws Throwable {
        try {
            new JCESecurityModule(null, "testJCESecurityModuleJceProviderClassName");
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            assertNull(ex.getMessage(), "ex.getMessage()");
        }
    }

    @Test
    public void testConstructorThrowsNullPointerException2() throws Throwable {
        Configuration cfg = new SubConfiguration();
        try {
            new JCESecurityModule(cfg, new Logger(), "testJCESecurityModuleRealm");
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException _) {
            //expected
        }
    }

    @Test
    public void testConstructorThrowsSMException() throws Throwable {
        try {
            new JCESecurityModule("testJCESecurityModuleLmkFile");
            fail("Expected SMException to be thrown");
        } catch (SMException ex) {
            // expected
        }
    }

    @Test
    public void testConstructorThrowsSMException2() throws Throwable {
        try {
            new JCESecurityModule("testJCESecurityModuleLmkFile", "");
            fail("Expected SMException to be thrown");
        } catch (SMException ex) {
            // expected
        }
    }

    @Test
    public void testConstructorThrowsSMException3() throws Throwable {
        try {
            new JCESecurityModule("testJCESecurityModuleLmkFile", null);
            fail("Expected SMException to be thrown");
        } catch (SMException ex) {
            // expected
        }
    }

    @Test
    public void testDecryptPINImplThrowsNullPointerException1() throws Throwable {
        try {
            new JCESecurityModule().decryptPINImpl(null);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"org.jpos.security.EncryptedPIN.getPINBlock()\" because \"pinUnderLmk\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }


    @Test
    public void testDecryptPINImplRejectsMalformedAccountNumber() throws Throwable {
        EncryptedPIN ep  =  new EncryptedPIN("B7D085B0EB9E0956",(byte)0, "12Characters");
        ep.setAccountNumber("12Characters");
        assertThrows(IllegalArgumentException.class, () -> jcesecmod.decryptPINImpl(ep));
    }

    @Test
    public void testEncryptPINImplThrowsNullPointerException5() throws Throwable {
        try {
            new JCESecurityModule().encryptPINImpl(null, "testJCESecurityModuleAccountNumber");
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"String.length()\" because \"pin\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testEncryptPINImplThrowsSMException() throws Throwable {
        try {
            new JCESecurityModule().encryptPINImpl("11Character", "12Characters");
            fail("Expected SMException to be thrown");
        } catch (SMException ex) {
            assertEquals("Invalid PIN decimal digits: 11Character", ex.getMessage(), "ex.getMessage()");
            assertNull(ex.getNested(), "ex.getNested()");
        }
    }

    @Test
    public void testEncryptPINImplThrowsSMException1() throws Throwable {
        try {
            jcesecmod.encryptPINImpl("12345678901", "11Character");
            fail("Expected SMException to be thrown");
        } catch (SMException ex) {
            assertEquals(
                    "Invalid Account Number: 11Character. The length of the account number must be 12 (the 12 right-most digits of the account number excluding the check digit)",
                    ex.getMessage(), "ex.getMessage()");
            assertNull(ex.getNested(), "ex.getNested()");
        }
    }

    @Test
    public void testEncryptPINImplThrowsSMException2() throws Throwable {
        try {
            jcesecmod.encryptPINImpl("12345678901", "13CharactersX");
            fail("Expected SMException to be thrown");
        } catch (SMException ex) {
            assertEquals(
                    "Invalid Account Number: 13CharactersX. The length of the account number must be 12 (the 12 right-most digits of the account number excluding the check digit)",
                    ex.getMessage(), "ex.getMessage()");
            assertNull(ex.getNested(), "ex.getNested()");
        }
    }

    @Test
    public void testEncryptPINImplThrowsSMException3() throws Throwable {
        try {
            jcesecmod.encryptPINImpl("1234567890123", "12Characters");
            fail("Expected SMException to be thrown");
        } catch (SMException ex) {
            assertEquals("Invalid PIN length: 13", ex.getMessage(), "ex.getMessage()");
            assertNull(ex.getNested(), "ex.getNested()");
        }
    }

    @Test
    public void testEncryptPINImplThrowsSMException4() throws Throwable {
        try {
            jcesecmod.encryptPINImpl("1234567890123", "testJCESecurityModuleAccountNumber");
            fail("Expected SMException to be thrown");
        } catch (SMException ex) {
            assertEquals("Invalid PIN length: 13", ex.getMessage(), "ex.getMessage()");
            assertNull(ex.getNested(), "ex.getNested()");
        }
    }

    @Test
    public void testEncryptPINImplRejectsMalformedAccountNumber() throws Throwable {
        assertThrows(IllegalArgumentException.class,
                () -> jcesecmod.encryptPINImpl("123456789012", "12Characters"));
    }

    @Test
    public void testExportKeyImplThrowsNullPointerException() throws Throwable {
        try {
            new JCESecurityModule().exportKeyImpl(null, new SecureDESKey((short) 100, "testJCESecurityModuleKeyType",
                    "FEFFFCFFECFFFFFFFDFFFFFFFEFFFFFFF1", "FEFFFCFFECFFFFFFFDFFFFFFFFECFFFFFEFEFFFFFFF1"));
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"org.jpos.security.SecureDESKey.getKeyBytes()\" because \"secureDESKey\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testExportKeyImplThrowsNullPointerException1() throws Throwable {
        try {
            new JCESecurityModule().exportKeyImpl(new SecureDESKey((short) 100, "testJCESecurityModuleKeyType",
                    "FEFFFCFFECFFFFFFFDFFFFFFFEFFFFFFF1", "FEFFFCFFECFFFFFFFDFFFFFFFFECFFFFFEFEFFFFFFF1"), new SecureDESKey());
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"java.util.Map.containsKey(Object)\" because \"this.keyTypeToLMKIndex\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testExportPINImplThrowsNullPointerException() throws Throwable {
        try {
            new JCESecurityModule().exportPINImpl(null, new SecureDESKey(), (byte) 0);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"org.jpos.security.EncryptedPIN.getAccountNumber()\" because \"pinUnderLmk\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testExportPINImpl() throws Throwable {
        EncryptedPIN ep = jcesecmod.encryptPINImpl("1234", "123456789012");
        EncryptedPIN pinUnderZPK = jcesecmod.exportPINImpl(ep, zpk, SMAdapter.FORMAT01);
        byte[] expected = ISOUtil.hex2byte("3C0CA40863092C3A");
        assertArrayEquals(expected, pinUnderZPK.getPINBlock());
        assertEquals(SMAdapter.FORMAT01, pinUnderZPK.getPINBlockFormat());
        assertEquals("123456789012", pinUnderZPK.getAccountNumber());
    }

    @Test
    public void testExportPINImplFormat05() throws Throwable {
        EncryptedPIN ep = jcesecmod.encryptPINImpl("1234", "123456789012");
        EncryptedPIN pinUnderZPKfmt05 = jcesecmod.exportPINImpl(ep, zpk, SMAdapter.FORMAT05);
        assertEquals(SMAdapter.FORMAT05, pinUnderZPKfmt05.getPINBlockFormat());
        assertEquals("123456789012", pinUnderZPKfmt05.getAccountNumber());
        EncryptedPIN ep2 = jcesecmod.importPINImpl(pinUnderZPKfmt05, zpk);
        String pin = jcesecmod.decryptPINImpl(ep2);
        assertEquals("1234", pin);
    }

    @Test
    public void testGenerateKeyImplThrowsNullPointerException() throws Throwable {
        try {
            new JCESecurityModule().generateKeyImpl((short) 100, "testJCESecurityModuleKeyType");
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"org.jpos.security.jceadapter.JCEHandler.generateDESKey(short)\" because \"this.jceHandler\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testImportKeyImplThrowsNullPointerException() throws Throwable {
        byte[] encryptedKey = new byte[2];
        try {
            new JCESecurityModule().importKeyImpl((short) 100, "testJCESecurityModuleKeyType", encryptedKey, new SecureDESKey(
                    (short) 100, "testJCESecurityModuleKeyType", "FEFFFCFFECFFFFFFFDFFFFFFFEFFFFFFF1",
                    "FEFFFCFFECFFFFFFFDFFFFFFFFECFFFFFEFEFFFFFFF1"), true);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"java.util.Map.containsKey(Object)\" because \"this.keyTypeToLMKIndex\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testImportKeyImplThrowsNullPointerException1() throws Throwable {
        try {
            new JCESecurityModule().importKeyImpl((short) 100, "testJCESecurityModuleKeyType", ">".getBytes(), null, true);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"org.jpos.security.SecureDESKey.getKeyBytes()\" because \"secureDESKey\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testImportPINImplThrowsNullPointerException() throws Throwable {
        try {
            new JCESecurityModule().importPINImpl(new EncryptedPIN("FEFFFCFFECFFFFFFFDFFFFFFFFFCFFFFFFFFFF", (byte) 0,
                    "testJCESecurityModuleAccountNumber"), null);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"org.jpos.security.SecureDESKey.getKeyBytes()\" because \"secureDESKey\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testImportPINImplThrowsNullPointerException1() throws Throwable {
        byte[] keyBytes = new byte[0];
        try {
            new JCESecurityModule().importPINImpl(new EncryptedPIN("FEFFFCFFECFFFFFFFDFFFFFFFFFCFFFFFFFFFF", (byte) 0,
                    "testJCESecurityModuleAccountNumber"), new SecureDESKey((short) 100, "testJCESecurityModuleKeyType", keyBytes,
                    "testString".getBytes()));
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"java.util.Map.containsKey(Object)\" because \"this.keyTypeToLMKIndex\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testImportPINImplThrowsNullPointerException2() throws Throwable {
        try {
            new JCESecurityModule().importPINImpl(null, new SecureDESKey());
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"org.jpos.security.EncryptedPIN.getAccountNumber()\" because \"pinUnderKd1\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testImportPINImpl() throws Throwable {
        EncryptedPIN pinUnderKd1 = new EncryptedPIN("3C0CA40863092C3A", SMAdapter.FORMAT01,"1234567890120");
        EncryptedPIN ep = jcesecmod.importPINImpl(pinUnderKd1, zpk);
        String pin = jcesecmod.decryptPINImpl(ep);
        assertEquals("1234", pin);
    }

    @Test
    public void testImportPINImplFormat05() throws Throwable {
        EncryptedPIN pinUnderZPKfmt05 = new EncryptedPIN("07438C40F225BF7D", SMAdapter.FORMAT05, "1234567890120");
        EncryptedPIN ep = jcesecmod.importPINImpl(pinUnderZPKfmt05, zpk);
        String pin = jcesecmod.decryptPINImpl(ep);
        assertEquals("1234", pin);
    }

    @Test
    public void testImportPINImplFormat05Other() throws Throwable {
        EncryptedPIN pinUnderZPKfmt05 = new EncryptedPIN("07438C40F225BF7D", SMAdapter.FORMAT05, "0210987654321");
        EncryptedPIN ep = jcesecmod.importPINImpl(pinUnderZPKfmt05, zpk);
        String pin = jcesecmod.decryptPINImpl(ep);
        assertEquals("1234", pin);
    }

    @Test
    public void testSetConfigurationThrowsConfigurationException() throws Throwable {
        JCESecurityModule jCESecurityModule = new JCESecurityModule();
        Configuration cfg = new SimpleConfiguration();
        try {
            jCESecurityModule.setConfiguration(cfg);
            fail("Expected ConfigurationException to be thrown");
        } catch (ConfigurationException ex) {
            // expected
        }
    }

    @Test
    public void testSetConfigurationThrowsConfigurationException1() throws Throwable {
        JCESecurityModule jCESecurityModule = new JCESecurityModule();
        jCESecurityModule.setLogger(Logger.getLogger("."), "testJCESecurityModuleRealm");
        try {
            jCESecurityModule.setConfiguration(new SimpleConfiguration());
            fail("Expected ConfigurationException to be thrown");
        } catch (ConfigurationException ex) {
            assertTrue(true, "Test completed without Exception");
            // dependencies on static and environment state led to removal of 8
            // assertions
        }
    }

    @Test
    public void testSetConfigurationThrowsNullPointerException() throws Throwable {
        JCESecurityModule jCESecurityModule = new JCESecurityModule();
        Configuration cfg = new SubConfiguration();
        try {
            jCESecurityModule.setConfiguration(cfg);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException _) {
            //expected
        }
    }

    @Test
    public void testTranslatePINImplThrowsNullPointerException() throws Throwable {
        try {
            new JCESecurityModule().translatePINImpl(new EncryptedPIN("testString".getBytes(), (byte) 0,
                    "testJCESecurityModuleAccountNumber"), null, new SecureDESKey(), (byte) 0);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"org.jpos.security.SecureDESKey.getKeyBytes()\" because \"secureDESKey\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testTranslatePINImplThrowsNullPointerException1() throws Throwable {
        byte[] keyBytes = new byte[0];
        try {
            new JCESecurityModule().translatePINImpl(new EncryptedPIN(), new SecureDESKey((short) 100,
                    "testJCESecurityModuleKeyType", keyBytes, "testString".getBytes()), new SecureDESKey(), (byte) 0);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"java.util.Map.containsKey(Object)\" because \"this.keyTypeToLMKIndex\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testTranslatePINImplThrowsNullPointerException2() throws Throwable {
        byte[] keyBytes = new byte[0];
        try {
            new JCESecurityModule().translatePINImpl(null, new SecureDESKey((short) 100, "testJCESecurityModuleKeyType", keyBytes,
                    "testString".getBytes()), new SecureDESKey(), (byte) 0);
            fail("Expected NullPointerException to be thrown");
        } catch (NullPointerException ex) {
            if (isJavaVersionAtMost(JAVA_14)) {
                assertNull(ex.getMessage(), "ex.getMessage()");
            } else {
                assertEquals("Cannot invoke \"java.util.Map.containsKey(Object)\" because \"this.keyTypeToLMKIndex\" is null", ex.getMessage(), "ex.getMessage()");
            }
        }
    }

    @Test
    public void testTranslatePINImpl() throws Throwable {
        EncryptedPIN pinUnderZPK = new EncryptedPIN("3C0CA40863092C3A", SMAdapter.FORMAT01,"1234567890120");
        EncryptedPIN pinUnderTPK = jcesecmod.translatePINImpl(pinUnderZPK, zpk, tpk, SMAdapter.FORMAT01);
        //Clear keys are that same so after translation expected result must be unchanged
        byte[] expected = ISOUtil.hex2byte("3C0CA40863092C3A");
        assertArrayEquals(expected, pinUnderTPK.getPINBlock());
        assertEquals(SMAdapter.FORMAT01, pinUnderTPK.getPINBlockFormat());
        assertEquals("123456789012", pinUnderTPK.getAccountNumber());
    }

    @Test
    public void testCalculateCVDImpl1() throws Throwable {
        String accountNo = "123456789012";
        String expDate = "1108";
        String serviceCode = "000";
        String expected = "204";
        String cvv = jcesecmod.calculateCVD(accountNo, cvk, null, expDate, serviceCode);
        assertEquals(expected, cvv);
    }

    @Test
    public void testVerifyCVDImpl1() throws Throwable {
        String accountNo = "123456789012";
        String expDate = "1108";
        String serviceCode = "000";
        String cvv = "204";
        boolean result = jcesecmod.verifyCVD(accountNo, cvk, null, cvv, expDate, serviceCode);
        assertTrue(result);
    }

    @Test
    public void testCalculateCVDImpl2() throws Throwable {
        String accountNo = "123456789012";
        String expDate = "1108";
        String serviceCode = "000";
        String expected = "453";
        String cvv = jcesecmod.calculateCVD(accountNo, cvkA, cvkB, expDate, serviceCode);
        assertEquals(expected, cvv);
    }

    @Test
    public void testVerifyCVDImpl2() throws Throwable {
        String accountNo = "123456789012";
        String expDate = "1108";
        String serviceCode = "000";
        String cvv = "453";
        boolean result = jcesecmod.verifyCVD(accountNo, cvkA, cvkB, cvv, expDate, serviceCode);
        assertTrue(result);
    }


    @Test
    public void testCalculateCAVVImpl1() throws Throwable {
        String accountNo = "123456789012";
        String upn = "1108";
        String authrc = "0";
        String sfarc = "00";
        String expected = "204";
        String cavv = jcesecmod.calculateCAVV(accountNo, cvk, upn, authrc, sfarc);
        assertEquals(expected, cavv);
    }

    @Test
    public void testVerifyCAVVImpl1() throws Throwable {
        String accountNo = "123456789012";
        String upn = "1108";
        String authrc = "0";
        String sfarc = "00";
        String cavv = "204";
        boolean result = jcesecmod.verifyCAVV(accountNo, cvk, cavv, upn, authrc, sfarc);
        assertTrue(result);
    }

    @Test
    public void testCalculateCAVVImpl2() throws Throwable {
        String accountNo = "123456789012";
        String upn = "1108";
        String authrc = "1";
        String sfarc = "00";
        String expected = "439";
        String cavv = jcesecmod.calculateCAVV(accountNo, cvk, upn, authrc, sfarc);
        assertEquals(expected, cavv);
    }

    @Test
    public void testVerifyCAVVImpl2() throws Throwable {
        String accountNo = "123456789012";
        String upn = "1108";
        String authrc = "1";
        String sfarc = "00";
        String cavv = "439";
        boolean result = jcesecmod.verifyCAVV(accountNo, cvk, cavv, upn, authrc, sfarc);
        assertTrue(result);
    }

    @Test
    public void testCalculateCAVVImplSMException() throws Throwable {
        assertThrows(SMException.class, () -> {
            String accountNo = "123456789012";
            String cavv = jcesecmod.calculateCAVV(accountNo, cvk, null, null, null);
        });
    }

    @Test
    public void testVerifyCAVVImplSMException() throws Throwable {
        assertThrows(SMException.class, () -> {
            String accountNo = "123456789012";
            boolean result = jcesecmod.verifyCAVV(accountNo, cvk, null, null, null, null);
        });
    }

    @Test
    public void testCalculatePVVImpl1() throws Throwable {
        SecureDESKey pvk = tpk; //pvk and zpk are same type
        int pvki = 0;
        String pvv = jcesecmod.calculatePVV(pinUnderLMK, pvk, null, pvki);
        String expected = "1226";
        assertEquals(expected, pvv);
    }

    @Test
    public void testVerifyPVVImpl1() throws Throwable {
        SecureDESKey pvk = tpk; //pvk and zpk are same type
        int pvki = 0;
        String pvv = "1226";
        boolean result = jcesecmod.verifyPVV(pinUnderTPK, tpk, pvk, null, pvki, pvv);
        assertTrue(result);
    }

    @Test
    public void testCalculatePVVImpl2() throws Throwable {
        int pvki = 0;
        String pvv = jcesecmod.calculatePVV(pinUnderLMK, pvkA, pvkB, pvki);
        String expected = "1226";
        assertEquals(expected, pvv);
    }

    @Test
    public void testVerifyPVVImpl2() throws Throwable {
        int pvki = 0;
        String pvv = "1226";
        boolean result = jcesecmod.verifyPVV(pinUnderTPK, tpk, pvkA, pvkB, pvki, pvv);
        assertTrue(result);
    }

    @Test
    public void testVerifyDCVVImpl1() throws Throwable {
        String accountNo = "1234567890123456";
        String expDate = "1310";
        String serviceCode = "226";
        String dcvv = "422";
        byte[] atc = ISOUtil.hex2byte("3210");
        boolean result = jcesecmod.verifydCVV(accountNo, imkac, dcvv, expDate
                        ,serviceCode, atc, MKDMethod.OPTION_A);
        assertTrue(result);
    }

    @Test
    public void testVerifyDCVVImpl2() throws Throwable {
        String accountNo = "123456789012";
        String expDate = "1310";
        String serviceCode = "226";
        String dcvv = "719";
        byte[] atc = ISOUtil.hex2byte("3210");
        boolean result = jcesecmod.verifydCVV(accountNo, imkac, dcvv, expDate
                        ,serviceCode, atc, MKDMethod.OPTION_A);
        assertTrue(result);
    }

    @Test
    public void testVerifyDCVVImpl3() throws Throwable {
        String accountNo = "123456789012";
        String expDate = "1310";
        String serviceCode = "226";
        String dcvv = "824";
        byte[] atc = ISOUtil.hex2byte("3210");
        boolean result = jcesecmod.verifydCVV(accountNo, imkac, dcvv, expDate
                        ,serviceCode, atc, MKDMethod.OPTION_B);
        assertTrue(result);
    }

    @Test
    public void testVerifyDCVVImpl4() throws Throwable {
        String accountNo = "1234567890123456789";
        String expDate = "1310";
        String serviceCode = "226";
        String dcvv = "562";
        byte[] atc = ISOUtil.hex2byte("3210");
        boolean result = jcesecmod.verifydCVV(accountNo, imkac, dcvv, expDate
                        ,serviceCode, atc, MKDMethod.OPTION_B);
        assertTrue(result);
    }

    @Test
    public void testVerifyDCVVImplException1() throws Throwable {
        String accountNo = "";
        String expDate = "1310";
        String serviceCode = "226";
        String dcvv = "562";
        byte[] atc = ISOUtil.hex2byte("3210");
        assertThrows(IllegalArgumentException.class, () -> {
            jcesecmod.verifydCVV(accountNo, imkac, dcvv, expDate
            ,serviceCode, atc, MKDMethod.OPTION_A);
        });
    }

    @Test
    public void testVerifyDCVVImplException2() throws Throwable {
        String accountNo = null;
        String expDate = "1310";
        String serviceCode = "226";
        String dcvv = "562";
        byte[] atc = ISOUtil.hex2byte("3210");
        assertThrows(IllegalArgumentException.class, () -> {
            jcesecmod.verifydCVV(accountNo, imkac, dcvv, expDate
              ,serviceCode, atc, MKDMethod.OPTION_A);
        });
    }

    @Test
    public void testVerifyCVC3Impl1() throws Throwable {
        String accountNo = "1234567890123456";
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("1234567890123456D12012061000110000000F");
        String cvc3 = "464";
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        boolean result = jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_A, cvc3);
        assertTrue(result);
    }

    @Test
    public void testVerifyCVC3Impl2() throws Throwable {
        String accountNo = "1234567890123456";
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("1234567890123456D12012061000110000000FFFFFFFFFFF");
        String cvc3 = "45423";
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        boolean result = jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_A, cvc3);
        assertTrue(result);
    }

    @Test
    public void testVerifyCVC3Impl3() throws Throwable {
        String accountNo = "1234567890123456";
        String accntSeqNo = "00";
        byte[] ivcvc3 = ISOUtil.hex2byte("CD76");
        String cvc3 = "39464";
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        boolean result = jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, ivcvc3, MKDMethod.OPTION_A, cvc3);
        assertTrue(result);
    }

    @Test
    public void testVerifyCVC3Impl4() throws Throwable {
        String accountNo = "1234567890123456";
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("1234567890123456D12012061000110000000F");
        String cvc3 = "03518";
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        boolean result = jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_B, cvc3);
        assertTrue(result);
    }

    @Test
    public void testVerifyCVC3Impl5() throws Throwable {
        String accountNo = "123456789012345";
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("123456789012345D12012061000110000000");
        String cvc3 = "12612";
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        boolean result = jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_B, cvc3);
        assertTrue(result);
    }

    @Test
    public void testVerifyCVC3ImplException6() throws Throwable {
        String accountNo = "1234567890123456";
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("123456789012345D12012061000110000000");
        String cvc3 = null;
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        boolean result = jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_A, cvc3);
        assertFalse(result);
    }

    @Test
    public void testVerifyCVC3RequiresThreeToFiveDigits() throws Throwable {
        String accountNo = "1234567890123456";
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("123456789012345D12012061000110000000");
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        String full = jcesecmod.generateCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_A);
        for (int digits = 3; digits <= 5; digits++)
            assertTrue(jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_A, full.substring(5 - digits)));
        for (String cvc3 : new String[] { "", full.substring(4), full.substring(3),
                        "0" + full, " " + full.substring(2), "abc" })
            assertFalse(jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_A, cvc3), "cvc3='" + cvc3 + "'");
    }

    @Test
    public void testVerifyCVC3ImplException2() throws Throwable {
        String accountNo = null;
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("123456789012345D12012061000110000000");
        String cvc3 = "12612";
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        assertThrows(SMException.class, () -> {
            jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
              ,upn, data, MKDMethod.OPTION_A, cvc3);
        });
    }

    @Test
    public void testGeneratedCVV_OptionA_KnownVector() throws Throwable {
        String accountNo = "1234567890123456";
        String expDate = "1310";
        String serviceCode = "226";
        byte[] atc = ISOUtil.hex2byte("3210");
        String result = jcesecmod.generatedCVV(accountNo, imkac, expDate
                        ,serviceCode, atc, MKDMethod.OPTION_A);
        assertEquals("422", result);
    }

    @Test
    public void testGeneratedCVV_OptionA_RoundTrip() throws Throwable {
        String accountNo = "1234567890123456";
        String expDate = "1310";
        String serviceCode = "226";
        byte[] atc = ISOUtil.hex2byte("3210");
        String generated = jcesecmod.generatedCVV(accountNo, imkac, expDate
                        ,serviceCode, atc, MKDMethod.OPTION_A);
        assertTrue(jcesecmod.verifydCVV(accountNo, imkac, generated, expDate
                        ,serviceCode, atc, MKDMethod.OPTION_A));
    }

    @Test
    public void testGeneratedCVV_OptionB_KnownVector() throws Throwable {
        String accountNo = "123456789012";
        String expDate = "1310";
        String serviceCode = "226";
        byte[] atc = ISOUtil.hex2byte("3210");
        String result = jcesecmod.generatedCVV(accountNo, imkac, expDate
                        ,serviceCode, atc, MKDMethod.OPTION_B);
        assertEquals("824", result);
    }

    @Test
    public void testGeneratedCVV_OptionB_RoundTrip() throws Throwable {
        String accountNo = "1234567890123456789";
        String expDate = "1310";
        String serviceCode = "226";
        byte[] atc = ISOUtil.hex2byte("3210");
        String generated = jcesecmod.generatedCVV(accountNo, imkac, expDate
                        ,serviceCode, atc, MKDMethod.OPTION_B);
        assertTrue(jcesecmod.verifydCVV(accountNo, imkac, generated, expDate
                        ,serviceCode, atc, MKDMethod.OPTION_B));
    }

    @Test
    public void testGeneratedCVV_RejectsEmptyAccountNo() throws Throwable {
        String accountNo = "";
        String expDate = "1310";
        String serviceCode = "226";
        byte[] atc = ISOUtil.hex2byte("3210");
        assertThrows(IllegalArgumentException.class, () -> {
            jcesecmod.generatedCVV(accountNo, imkac, expDate
              ,serviceCode, atc, MKDMethod.OPTION_A);
        });
    }

    @Test
    public void testGenerateCVC3_OptionA_KnownVector() throws Throwable {
        String accountNo = "1234567890123456";
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("1234567890123456D12012061000110000000FFFFFFFFFFF");
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        String result = jcesecmod.generateCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_A);
        assertEquals("45423", result);
    }

    @Test
    public void testGenerateCVC3_OptionA_IVCVC3() throws Throwable {
        String accountNo = "1234567890123456";
        String accntSeqNo = "00";
        byte[] ivcvc3 = ISOUtil.hex2byte("CD76");
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        String result = jcesecmod.generateCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, ivcvc3, MKDMethod.OPTION_A);
        assertEquals("39464", result);
    }

    @Test
    public void testGenerateCVC3_OptionA_RoundTrip() throws Throwable {
        String accountNo = "1234567890123456";
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("1234567890123456D12012061000110000000F");
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        String generated = jcesecmod.generateCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_A);
        assertTrue(jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_A, generated));
    }

    @Test
    public void testGenerateCVC3_OptionB_KnownVector() throws Throwable {
        String accountNo = "1234567890123456";
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("1234567890123456D12012061000110000000F");
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        String result = jcesecmod.generateCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_B);
        assertEquals("03518", result);
    }

    @Test
    public void testGenerateCVC3_OptionB_RoundTrip() throws Throwable {
        String accountNo = "123456789012345";
        String accntSeqNo = "00";
        byte[] data = ISOUtil.hex2byte("123456789012345D12012061000110000000");
        byte[] atc = ISOUtil.hex2byte("2710");
        byte[] upn = ISOUtil.hex2byte("00002710");
        String generated = jcesecmod.generateCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_B);
        assertTrue(jcesecmod.verifyCVC3(imkcvc3, accountNo, accntSeqNo, atc
                        ,upn, data, MKDMethod.OPTION_B, generated));
    }

    @Test
    public void testGenerateARPCImpl_VSDC_M1() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("26C8A1042D1CAF3E");
        byte[] arc    = ISOUtil.hex2byte("3030");
        byte[] arpc   = ISOUtil.hex2byte("98DE7C7B3D80A831");
        byte[] result = jcesecmod.generateARPC(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test
    public void testGenerateARPCImpl_VSDC_M2() throws Throwable {
        assertThrows(SMException.class, () -> {
            byte[] arqc   = ISOUtil.hex2byte("26C8A1042D1CAF3E");
            byte[] csu    = ISOUtil.hex2byte("00120000");
            byte[] arpc   = ISOUtil.hex2byte("701E5370");
            byte[] result = jcesecmod.generateARPC(MKDMethod.OPTION_A, SKDMethod.VSDC
                            ,imkac, accountNoA, accountNoA_CSN, arqc
                            ,etd.getATC(), null
                            ,ARPCMethod.METHOD_2, csu, null);
            assertArrayEquals(arpc, result);
        });
    }

    @Test
    public void testGenerateARPCImpl_MCHIP_M1() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("AC8074C9E62EE6EF");
        byte[] arc    = ISOUtil.hex2byte("0012");
        byte[] arpc   = ISOUtil.hex2byte("5B5B712F9A644774");
        byte[] result = jcesecmod.generateARPC(MKDMethod.OPTION_A, SKDMethod.MCHIP
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), etd.getUPN()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test
    public void testGenerateARPCImpl_MCHIP_M2() throws Throwable {
        assertThrows(SMException.class, () -> {
            byte[] arqc   = ISOUtil.hex2byte("AC8074C9E62EE6EF");
            byte[] csu    = ISOUtil.hex2byte("00120000");
            byte[] arpc   = ISOUtil.hex2byte("C5868248");
            byte[] result = jcesecmod.generateARPC(MKDMethod.OPTION_A, SKDMethod.MCHIP
                            ,imkac, accountNoA, accountNoA_CSN, arqc
                            ,etd.getATC(), etd.getUPN()
                            ,ARPCMethod.METHOD_2, csu, null);
            assertArrayEquals(arpc, result);
        });
    }

    @Test
    public void testGenerateARPCImpl_CSKD_M1() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("55BE45DD2C9E0CBF");
        byte[] arc    = ISOUtil.hex2byte("0012");
        byte[] arpc   = ISOUtil.hex2byte("01BAE8DE6A0DE9E0");
        byte[] result = jcesecmod.generateARPC(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test
    public void testGenerateARPCImpl_CSKD_M2() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("55BE45DD2C9E0CBF");
        byte[] csu    = ISOUtil.hex2byte("00120000");
        byte[] arpc   = ISOUtil.hex2byte("B4C698B6");
        byte[] result = jcesecmod.generateARPC(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null
                        ,ARPCMethod.METHOD_2, csu, null);
        assertArrayEquals(arpc, result);
    }

    @Test
    public void testVerifyARQCImpl_VSDC_P00() throws Throwable {
        byte[] arqc    = ISOUtil.hex2byte("26C8A1042D1CAF3E");
        boolean result = jcesecmod.verifyARQC(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataNoPad()
        );
        assertTrue(result);
    }

    @Test
    public void testVerifyARQCImpl_VSDC_P80() throws Throwable {
        byte[] arqc    = ISOUtil.hex2byte("2263CD868F3E0234");
        boolean result = jcesecmod.verifyARQC(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataPad80()
        );
        assertTrue(result);
    }

    @Test
    public void testVerifyARQCImpl_MCHIP_P00() throws Throwable {
        byte[] arqc    = ISOUtil.hex2byte("9FFD1D52AE0EC0F3");
        boolean result = jcesecmod.verifyARQC(MKDMethod.OPTION_A, SKDMethod.MCHIP
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), etd.getUPN(), etd.getDataNoPad()
        );
        assertTrue(result);
    }

    @Test
    public void testVerifyARQCImpl_MCHIP_P80() throws Throwable {
        byte[] arqc    = ISOUtil.hex2byte("AC8074C9E62EE6EF");
        boolean result = jcesecmod.verifyARQC(MKDMethod.OPTION_A, SKDMethod.MCHIP
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), etd.getUPN(), etd.getDataPad80()
        );
        assertTrue(result);
    }

    @Test
    public void testVerifyARQCImpl_CSKD_P00() throws Throwable {
        byte[] arqc    = ISOUtil.hex2byte("36DBEE15F36B1E7F");
        boolean result = jcesecmod.verifyARQC(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataNoPad()
        );
        assertTrue(result);
    }

    @Test
    public void testVerifyARQCImpl_CSKD_P80() throws Throwable {
        byte[] arqc    = ISOUtil.hex2byte("55BE45DD2C9E0CBF");
        boolean result = jcesecmod.verifyARQC(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataPad80()
        );
        assertTrue(result);
    }

    @Test
    public void testGenerateApplicationCryptogram_VSDC_P00() throws Throwable {
        byte[] expected = ISOUtil.hex2byte("26C8A1042D1CAF3E");
        byte[] result = jcesecmod.generateApplicationCryptogram(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imkac, accountNoA, accountNoA_CSN
                        ,etd.getATC(), null, etd.getDataNoPad()
        );
        assertArrayEquals(expected, result);
    }

    @Test
    public void testGenerateApplicationCryptogram_VSDC_P80() throws Throwable {
        byte[] expected = ISOUtil.hex2byte("2263CD868F3E0234");
        byte[] result = jcesecmod.generateApplicationCryptogram(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imkac, accountNoA, accountNoA_CSN
                        ,etd.getATC(), null, etd.getDataPad80()
        );
        assertArrayEquals(expected, result);
    }

    @Test
    public void testGenerateApplicationCryptogram_MCHIP_P00() throws Throwable {
        byte[] expected = ISOUtil.hex2byte("9FFD1D52AE0EC0F3");
        byte[] result = jcesecmod.generateApplicationCryptogram(MKDMethod.OPTION_A, SKDMethod.MCHIP
                        ,imkac, accountNoA, accountNoA_CSN
                        ,etd.getATC(), etd.getUPN(), etd.getDataNoPad()
        );
        assertArrayEquals(expected, result);
    }

    @Test
    public void testGenerateApplicationCryptogram_MCHIP_P80() throws Throwable {
        byte[] expected = ISOUtil.hex2byte("AC8074C9E62EE6EF");
        byte[] result = jcesecmod.generateApplicationCryptogram(MKDMethod.OPTION_A, SKDMethod.MCHIP
                        ,imkac, accountNoA, accountNoA_CSN
                        ,etd.getATC(), etd.getUPN(), etd.getDataPad80()
        );
        assertArrayEquals(expected, result);
    }

    @Test
    public void testGenerateApplicationCryptogram_CSKD_P00() throws Throwable {
        byte[] expected = ISOUtil.hex2byte("36DBEE15F36B1E7F");
        byte[] result = jcesecmod.generateApplicationCryptogram(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN
                        ,etd.getATC(), null, etd.getDataNoPad()
        );
        assertArrayEquals(expected, result);
    }

    @Test
    public void testGenerateApplicationCryptogram_CSKD_P80() throws Throwable {
        byte[] expected = ISOUtil.hex2byte("55BE45DD2C9E0CBF");
        byte[] result = jcesecmod.generateApplicationCryptogram(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN
                        ,etd.getATC(), null, etd.getDataPad80()
        );
        assertArrayEquals(expected, result);
    }

    @Test
    public void testGenerateApplicationCryptogram_VSDC_P00_RoundTrip() throws Throwable {
        byte[] generated = jcesecmod.generateApplicationCryptogram(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imkac, accountNoA, accountNoA_CSN
                        ,etd.getATC(), null, etd.getDataNoPad()
        );
        assertTrue(jcesecmod.verifyARQC(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imkac, accountNoA, accountNoA_CSN, generated
                        ,etd.getATC(), null, etd.getDataNoPad()
        ));
    }

    @Test
    public void testGenerateApplicationCryptogram_RejectsUnsupportedSKD() throws Throwable {
        assertThrows(SMException.class, () -> {
            jcesecmod.generateApplicationCryptogram(MKDMethod.OPTION_A, SKDMethod.AEPIS_V40
                            ,imkac, accountNoA, accountNoA_CSN
                            ,etd.getATC(), null, etd.getDataNoPad()
            );
        });
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_VSDC_P00_M1() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("26C8A1042D1CAF3E");
        byte[] arc    = ISOUtil.hex2byte("3030");
        byte[] arpc   = ISOUtil.hex2byte("98DE7C7B3D80A831");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataNoPad()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_VSDC_P80_M1() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("2263CD868F3E0234");
        byte[] arc    = ISOUtil.hex2byte("3030");
        byte[] arpc   = ISOUtil.hex2byte("5A1D15A96C035C4F");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataPad80()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test
    public void testVerifyARQCGenerateARPCImpl_VSDC_P00_M2() throws Throwable {
        assertThrows(SMException.class, () -> {
            byte[] arqc   = ISOUtil.hex2byte("26C8A1042D1CAF3E");
            byte[] csu    = ISOUtil.hex2byte("00120000");
            byte[] arpc   = ISOUtil.hex2byte("701E5370");
            byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.VSDC
                            ,imkac, accountNoA, accountNoA_CSN, arqc
                            ,etd.getATC(), null, etd.getDataNoPad()
                            ,ARPCMethod.METHOD_2, csu, null);
            assertArrayEquals(arpc, result);
        });
    }

    @Test
    public void testVerifyARQCGenerateARPCImpl_VSDC_P80_M2() throws Throwable {
        assertThrows(SMException.class, () -> {
            byte[] arqc   = ISOUtil.hex2byte("2263CD868F3E0234");
            byte[] csu    = ISOUtil.hex2byte("00120000");
            byte[] arpc   = ISOUtil.hex2byte("4A344A05");
            byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.VSDC
                            ,imkac, accountNoA, accountNoA_CSN, arqc
                            ,etd.getATC(), null, etd.getDataPad80()
                            ,ARPCMethod.METHOD_2, csu, null);
            assertArrayEquals(arpc, result);
        });
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_MCHIP_P00_M1() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("9FFD1D52AE0EC0F3");
        byte[] arc    = ISOUtil.hex2byte("0012");
        byte[] arpc   = ISOUtil.hex2byte("20DCD25599B060B5");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.MCHIP
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), etd.getUPN(), etd.getDataNoPad()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_MCHIP_P80_M1() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("AC8074C9E62EE6EF");
        byte[] arc    = ISOUtil.hex2byte("0012");
        byte[] arpc   = ISOUtil.hex2byte("5B5B712F9A644774");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.MCHIP
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), etd.getUPN(), etd.getDataPad80()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test
    public void testVerifyARQCGenerateARPCImpl_MCHIP_P00_M2() throws Throwable {
        assertThrows(SMException.class, () -> {
            byte[] arqc   = ISOUtil.hex2byte("9FFD1D52AE0EC0F3");
            byte[] csu    = ISOUtil.hex2byte("00120000");
            byte[] arpc   = ISOUtil.hex2byte("24E13D5D");
            byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.MCHIP
                            ,imkac, accountNoA, accountNoA_CSN, arqc
                            ,etd.getATC(), etd.getUPN(), etd.getDataNoPad()
                            ,ARPCMethod.METHOD_2, csu, null);
            assertArrayEquals(arpc, result);
        });
    }

    @Test
    public void testVerifyARQCGenerateARPCImpl_MCHIP_P80_M2() throws Throwable {
        assertThrows(SMException.class, () -> {
            byte[] arqc   = ISOUtil.hex2byte("AC8074C9E62EE6EF");
            byte[] csu    = ISOUtil.hex2byte("00120000");
            byte[] arpc   = ISOUtil.hex2byte("C5868248");
            byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.MCHIP
                            ,imkac, accountNoA, accountNoA_CSN, arqc
                            ,etd.getATC(), etd.getUPN(), etd.getDataPad80()
                            ,ARPCMethod.METHOD_2, csu, null);
            assertArrayEquals(arpc, result);
        });
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_CSKD_P00_M1() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("36DBEE15F36B1E7F");
        byte[] arc    = ISOUtil.hex2byte("0012");
        byte[] arpc   = ISOUtil.hex2byte("0E56BBA476EB5588");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataNoPad()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test //OK + panpsn_ob_fix
    public void testVerifyARQCGenerateARPCImpl_CSKD_P00_M1_OB() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("36DBEE15F36B1E7F");
        byte[] arc    = ISOUtil.hex2byte("0012");
        byte[] arpc   = ISOUtil.hex2byte("0E56BBA476EB5588");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_B, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataNoPad()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_CSKD_P00_M1_OA_P19() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("36DBEE15F36B1E7F");
        byte[] arc    = ISOUtil.hex2byte("0012");
        byte[] arpc   = ISOUtil.hex2byte("0E56BBA476EB5588");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoB, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataNoPad()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_CSKD_P00_M1_OB_P19() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("FD4271966BB0E366");
        byte[] arc    = ISOUtil.hex2byte("0012");
        byte[] arpc   = ISOUtil.hex2byte("1882BCA130A38D6C");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_B, SKDMethod.EMV_CSKD
                        ,imkac, accountNoB, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataNoPad()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_CSKD_P80_M1() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("55BE45DD2C9E0CBF");
        byte[] arc    = ISOUtil.hex2byte("0012");
        byte[] arpc   = ISOUtil.hex2byte("01BAE8DE6A0DE9E0");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataPad80()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_CSKD_P80_M1_OB_P19() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("78289F2805494561");
        byte[] arc    = ISOUtil.hex2byte("0012");
        byte[] arpc   = ISOUtil.hex2byte("C99AF51220D865E3");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_B, SKDMethod.EMV_CSKD
                        ,imkac, accountNoB, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataPad80()
                        ,ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(arpc, result);
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_CSKD_P00_M2() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("36DBEE15F36B1E7F");
        byte[] csu    = ISOUtil.hex2byte("00120000");
        byte[] arpc   = ISOUtil.hex2byte("332CD266");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataNoPad()
                        ,ARPCMethod.METHOD_2, csu, null);
        assertArrayEquals(arpc, result);
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_CSKD_P00_M2_OB_P19() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("FD4271966BB0E366");
        byte[] csu    = ISOUtil.hex2byte("00120000");
        byte[] arpc   = ISOUtil.hex2byte("5CA2E0BC");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_B, SKDMethod.EMV_CSKD
                        ,imkac, accountNoB, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataNoPad()
                        ,ARPCMethod.METHOD_2, csu, null);
        assertArrayEquals(arpc, result);
    }

    @Test //OK
    public void testVerifyARQCGenerateARPCImpl_CSKD_P80_M2() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("55BE45DD2C9E0CBF");
        byte[] csu    = ISOUtil.hex2byte("00120000");
        byte[] arpc   = ISOUtil.hex2byte("B4C698B6");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_A, SKDMethod.EMV_CSKD
                        ,imkac, accountNoA, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataPad80()
                        ,ARPCMethod.METHOD_2, csu, null);
        assertArrayEquals(arpc, result);
    }

    @Test
    public void testVerifyARQCGenerateARPCImpl_CSKD_P80_M2_OB_P19() throws Throwable {
        byte[] arqc   = ISOUtil.hex2byte("78289F2805494561");
        byte[] csu    = ISOUtil.hex2byte("00120000");
        byte[] arpc   = ISOUtil.hex2byte("26630C18");
        byte[] result = jcesecmod.verifyARQCGenerateARPC(MKDMethod.OPTION_B, SKDMethod.EMV_CSKD
                        ,imkac, accountNoB, accountNoA_CSN, arqc
                        ,etd.getATC(), null, etd.getDataPad80()
                        ,ARPCMethod.METHOD_2, csu, null);
        assertArrayEquals(arpc, result);
    }

    @Test
    public void testGenerateSM_MACImpl1() throws Throwable {
        String accountNo = accountNoA;
        String accntSeqNo = accountNoA_CSN;
        byte[] apdu = apdu01;
        byte[] atc = atc01;
        byte[] arqc = arqc01;
        byte[] data  = ISOUtil.hex2byte("1122334455667788");
        apdu = ISOUtil.concat(apdu, atc);
        apdu = ISOUtil.concat(apdu, arqc);
        apdu = ISOUtil.concat(apdu, data);
        byte[] result = jcesecmod.generateSM_MAC(MKDMethod.OPTION_A, SKDMethod.MCHIP
                        ,imksmi, accountNo, accntSeqNo, atc, arqc, apdu);
        assertArrayEquals(ISOUtil.hex2byte("217CF53EA0E7C327"), result);
    }

    @Test
    public void testGenerateSM_MACImpl2() throws Throwable {
        String accountNo = accountNoA;
        String accntSeqNo = accountNoA_CSN;
        byte[] apdu = apdu01;
        byte[] atc = atc01;
        byte[] arqc = arqc01;
        byte[] data  = ISOUtil.hex2byte("11");
        apdu = ISOUtil.concat(apdu, atc);
        apdu = ISOUtil.concat(apdu, arqc);
        apdu = ISOUtil.concat(apdu, data);
        byte[] result = jcesecmod.generateSM_MAC(MKDMethod.OPTION_A, SKDMethod.MCHIP
                        ,imksmi, accountNo, accntSeqNo, atc, arqc, apdu);
        assertArrayEquals(ISOUtil.hex2byte("5E14A5A5C4B98C0C"), result);
    }

    @Test
    public void testGenerateSM_MACImpl3() throws Throwable {
        String accountNo = accountNoA;
        String accntSeqNo = accountNoA_CSN;
        byte[] apdu = apdu01;
        byte[] atc = atc01;
        byte[] arqc = arqc01;
        byte[] data  = ISOUtil.hex2byte("1122334455667788");
        apdu = ISOUtil.concat(apdu, atc);
        apdu = ISOUtil.concat(apdu, arqc);
        apdu = ISOUtil.concat(apdu, data);
        byte[] result = jcesecmod.generateSM_MAC(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imksmi, accountNo, accntSeqNo, atc, arqc, apdu);
        assertArrayEquals(ISOUtil.hex2byte("E218CC0B7FEC6876"), result);
    }

    @Test
    public void testGenerateSM_MACImpl4() throws Throwable {
        String accountNo = accountNoA;
        String accntSeqNo = accountNoA_CSN;
        byte[] apdu = apdu01;
        byte[] atc = atc01;
        byte[] arqc = arqc01;
        byte[] data  = ISOUtil.hex2byte("11");
        apdu = ISOUtil.concat(apdu, atc);
        apdu = ISOUtil.concat(apdu, arqc);
        apdu = ISOUtil.concat(apdu, data);
        byte[] result = jcesecmod.generateSM_MAC(MKDMethod.OPTION_A, SKDMethod.VSDC
                        ,imksmi, accountNo, accntSeqNo, atc, arqc, apdu);
        assertArrayEquals(ISOUtil.hex2byte("C1F2C04136BD48E6"), result);
    }


    @Test
    public void testTranslatePINGenerateSM_MACImpl1() throws Throwable {
        String accountNo = accountNoA;
        String accntSeqNo = accountNoA_CSN;
        byte[] apdu = apdu01;
        byte[] atc = atc01;
        byte[] arqc = arqc01;
        EncryptedPIN pin  =  pinUnderZPK;
        apdu = ISOUtil.concat(apdu, atc);
        apdu = ISOUtil.concat(apdu, arqc);
        EncryptedPIN expectdPIN = new EncryptedPIN("F473D25D9B478970", SMAdapter.FORMAT34, accountNo);
        Pair<EncryptedPIN, byte[]> result = jcesecmod.translatePINGenerateSM_MAC(
                         MKDMethod.OPTION_A, SKDMethod.MCHIP, null
                        ,imksmi, accountNo, accntSeqNo, atc, arqc, apdu
                        ,null, pin, zpk, imksmc, null, SMAdapter.FORMAT34);
        assertArrayEquals(expectdPIN.getPINBlock(), result.getValue0().getPINBlock());
        assertArrayEquals(ISOUtil.hex2byte("831B043B4A314FD2"), result.getValue1());
    }

    @Test
    public void testTranslatePINGenerateSM_MACImpl2() throws Throwable {
        String accountNo = accountNoA;
        String accntSeqNo = accountNoA_CSN;
        byte[] apdu = apdu01;
        byte[] atc = atc01;
        byte[] arqc = arqc01;
        EncryptedPIN pin  =  pinUnderZPK;
        apdu = ISOUtil.concat(apdu, atc);
        apdu = ISOUtil.concat(apdu, arqc);
        EncryptedPIN expectdPIN = new EncryptedPIN("E60663E4B11CDB2DE4667CC9433384B4", SMAdapter.FORMAT41, accountNo);
        Pair<EncryptedPIN, byte[]> result = jcesecmod.translatePINGenerateSM_MAC(
                         MKDMethod.OPTION_A, SKDMethod.EMV_CSKD, null
                        ,imksmi, accountNo, accntSeqNo, atc, arqc, apdu
                        ,null, pin, zpk, imksmc, imkac, SMAdapter.FORMAT41);
        assertArrayEquals(expectdPIN.getPINBlock(), result.getValue0().getPINBlock());
        assertArrayEquals(ISOUtil.hex2byte("0405DB9BFB25BE6F"), result.getValue1());
    }

    @Test
    public void testTranslatePINGenerateSM_MACImpl3() throws Throwable {
        String accountNo = accountNoA;
        String accntSeqNo = accountNoA_CSN;
        byte[] apdu = apdu01;
        byte[] atc = atc01;
        byte[] arqc = arqc01;
        EncryptedPIN pin  =  pinUnderZPK;
        apdu = ISOUtil.concat(apdu, atc);
        apdu = ISOUtil.concat(apdu, arqc);
        EncryptedPIN expectdPIN = new EncryptedPIN("158C4C2E67041975DEB907E2E57EC85D", SMAdapter.FORMAT41, accountNo);
        Pair<EncryptedPIN, byte[]> result = jcesecmod.translatePINGenerateSM_MAC(
                         MKDMethod.OPTION_A, SKDMethod.EMV_CSKD, PaddingMethod.VSDC
                        ,imksmi, accountNo, accntSeqNo, atc, arqc, apdu
                        ,null, pin, zpk, imksmc, imkac, SMAdapter.FORMAT41);
        assertArrayEquals(expectdPIN.getPINBlock(), result.getValue0().getPINBlock());
        assertArrayEquals(ISOUtil.hex2byte("7DE6117DEB56D37F"), result.getValue1());
    }

    @Test
    public void testTranslatePINGenerateSM_MACImpl4() throws Throwable {
        String accountNo = accountNoA;
        String accntSeqNo = accountNoA_CSN;
        byte[] apdu = apdu01;
        byte[] atc = atc01;
        byte[] arqc = arqc01;
        EncryptedPIN pin  =  pinUnderZPK;
        apdu = ISOUtil.concat(apdu, atc);
        apdu = ISOUtil.concat(apdu, arqc);
        EncryptedPIN expectdPIN = new EncryptedPIN("F473D25D9B478970E72651C08FE487EF", SMAdapter.FORMAT34, accountNo);
        Pair<EncryptedPIN, byte[]> result = jcesecmod.translatePINGenerateSM_MAC(
                         MKDMethod.OPTION_A, SKDMethod.EMV_CSKD, null
                        ,imksmi, accountNo, accntSeqNo, atc, arqc, apdu
                        ,null, pin, zpk, imksmc, null, SMAdapter.FORMAT34);
        assertArrayEquals(expectdPIN.getPINBlock(), result.getValue0().getPINBlock());
        assertArrayEquals(ISOUtil.hex2byte("299E98C2B5A38B27"), result.getValue1());
    }

    @Test
    public void testTranslatePINGenerateSM_MACImpl5() throws Throwable {
        String accountNo = accountNoA;
        String accntSeqNo = accountNoA_CSN;
        byte[] apdu = apdu01;
        byte[] atc = atc01;
        byte[] arqc = arqc01;
        EncryptedPIN pin  =  pinUnderZPK;
        apdu = ISOUtil.concat(apdu, atc);
        apdu = ISOUtil.concat(apdu, arqc);
        EncryptedPIN expectdPIN = new EncryptedPIN("EF0F091EDA14326440C47C0F7C572473", SMAdapter.FORMAT41, accountNo);
        Pair<EncryptedPIN, byte[]> result = jcesecmod.translatePINGenerateSM_MAC(
                         MKDMethod.OPTION_A, SKDMethod.VSDC, null
                        ,imksmi, accountNo, accntSeqNo, atc, arqc, apdu
                        ,null, pin, zpk, imksmc, imkac, SMAdapter.FORMAT41);
        assertArrayEquals(expectdPIN.getPINBlock(), result.getValue0().getPINBlock());
        assertArrayEquals(ISOUtil.hex2byte("9F1B829D179E55C2"), result.getValue1());
    }

    @Test
    public void testTranslatePINGenerateSM_MACImpl6() throws Throwable {
        String accountNo = accountNoA;
        String accntSeqNo = accountNoA_CSN;
        byte[] apdu = apdu01;
        byte[] atc = atc01;
        byte[] arqc = arqc01;
        EncryptedPIN oldpin= new EncryptedPIN("33BADC0F07C6FB29", SMAdapter.FORMAT01, accountNo);
        EncryptedPIN pin   = pinUnderZPK;
        apdu = ISOUtil.concat(apdu, atc);
        apdu = ISOUtil.concat(apdu, arqc);
        EncryptedPIN expectdPIN = new EncryptedPIN("74253653C81CE99140C47C0F7C572473", SMAdapter.FORMAT42, accountNo);
        Pair<EncryptedPIN, byte[]> result = jcesecmod.translatePINGenerateSM_MAC(
                         MKDMethod.OPTION_A, SKDMethod.VSDC, null
                        ,imksmi, accountNo, accntSeqNo, atc, arqc, apdu
                        ,oldpin, pin, zpk, imksmc, imkac, SMAdapter.FORMAT42);
        assertArrayEquals(expectdPIN.getPINBlock(), result.getValue0().getPINBlock());
        assertArrayEquals(ISOUtil.hex2byte("6F403E51DCE1E4A6"), result.getValue1());
    }

    @Test
    public void testEncryptDataImplECB_8Bytes() throws Throwable {
        byte[] b = testData01;
        b = jcesecmod.encryptDataImpl(CipherMode.ECB, dek, b, null);
        assertArrayEquals(ISOUtil.hex2byte("ABFA6F3C28A8CB0C"), b);
    }

    @Test
    public void testEncryptDataImplECB_16Bytes() throws Throwable {
        byte[] b = testData02;
        b = jcesecmod.encryptDataImpl(CipherMode.ECB, dek, b, null);
        assertArrayEquals(ISOUtil.hex2byte("ABFA6F3C28A8CB0CABFA6F3C28A8CB0C"), b);
    }

    @Test
    public void testEncryptDataImplCBC_8Bytes() throws Throwable {
        byte[] b = testData01;
        byte[] iv = new byte[8];
        b = jcesecmod.encryptDataImpl(CipherMode.CBC, dek, b, iv);
        assertArrayEquals(ISOUtil.hex2byte("ABFA6F3C28A8CB0C"), b);
        assertArrayEquals(ISOUtil.hex2byte("ABFA6F3C28A8CB0C"), iv);
    }

    @Test
    public void testEncryptDataImplCBC_16Bytes() throws Throwable {
        byte[] b = testData02;
        byte[] iv = new byte[8];
        b = jcesecmod.encryptDataImpl(CipherMode.CBC, dek, b, iv);
        assertArrayEquals(ISOUtil.hex2byte("ABFA6F3C28A8CB0C99C22188F56DAE9F"), b);
        assertArrayEquals(ISOUtil.hex2byte("99C22188F56DAE9F"), iv);
    }

    @Test
    public void testEncryptDataImplCFB8_8Bytes() throws Throwable {
        byte[] b = testData01;
        byte[] iv = new byte[8];
        b = jcesecmod.encryptDataImpl(CipherMode.CFB8, dek, b, iv);
        assertArrayEquals(ISOUtil.hex2byte("6F5DF407E1691DB1"), b);
        assertArrayEquals(ISOUtil.hex2byte("6F5DF407E1691DB1"), iv);
    }

    @Test
    public void testEncryptDataImplCFB8_16Bytes() throws Throwable {
        byte[] b = testData02;
        byte[] iv = new byte[8];
        b = jcesecmod.encryptDataImpl(CipherMode.CFB8, dek, b, iv);
        assertArrayEquals(ISOUtil.hex2byte("6F5DF407E1691DB1B049507DB318D6E2"), b);
        assertArrayEquals(ISOUtil.hex2byte("B049507DB318D6E2"), iv);
    }

    @Test
    public void testEncryptDataImplCFB64_8Bytes() throws Throwable {
        byte[] b = testData01;
        byte[] iv = new byte[8];
        b = jcesecmod.encryptDataImpl(CipherMode.CFB64, dek, b, iv);
        assertArrayEquals(ISOUtil.hex2byte("6FA0EA8C194EDCFC"), b);
        assertArrayEquals(ISOUtil.hex2byte("6FA0EA8C194EDCFC"), iv);
    }

    @Test
    public void testEncryptDataImplCFB64_16Bytes() throws Throwable {
        byte[] b = testData02;
        byte[] iv = new byte[8];
        b = jcesecmod.encryptDataImpl(CipherMode.CFB64, dek, b, iv);
        assertArrayEquals(ISOUtil.hex2byte("6FA0EA8C194EDCFCC5028844E9D2FADF"), b);
        assertArrayEquals(ISOUtil.hex2byte("C5028844E9D2FADF"), iv);
    }

    @Test
    public void testDecryptDataImplECB_8Bytes() throws Throwable {
        byte[] b = ISOUtil.hex2byte("ABFA6F3C28A8CB0C");
        b = jcesecmod.decryptDataImpl(CipherMode.ECB, dek, b, null);
        assertArrayEquals(testData01, b);
    }

    @Test
    public void testDecryptDataImplECB_16Bytes() throws Throwable {
        byte[] b = ISOUtil.hex2byte("ABFA6F3C28A8CB0CABFA6F3C28A8CB0C");
        b = jcesecmod.decryptDataImpl(CipherMode.ECB, dek, b, null);
        assertArrayEquals(testData02, b);
    }

    @Test
    public void testDecryptDataImplCBC_8Bytes() throws Throwable {
        byte[] b = ISOUtil.hex2byte("ABFA6F3C28A8CB0C");
        byte[] iv = new byte[8];
        b = jcesecmod.decryptDataImpl(CipherMode.CBC, dek, b, iv);
        assertArrayEquals(testData01, b);
        assertArrayEquals(testData01, iv);
    }

    @Test
    public void testDecryptDataImplCBC_16Bytes() throws Throwable {
        byte[] b = ISOUtil.hex2byte("ABFA6F3C28A8CB0C99C22188F56DAE9F");
        byte[] iv = new byte[8];
        b = jcesecmod.decryptDataImpl(CipherMode.CBC, dek, b, iv);
        assertArrayEquals(testData02, b);
        assertArrayEquals(testData01, iv);
    }

    @Test
    public void testDecryptDataImplCFB8_8Bytes() throws Throwable {
        byte[] b = ISOUtil.hex2byte("6F5DF407E1691DB1");
        byte[] iv = new byte[8];
        b = jcesecmod.decryptDataImpl(CipherMode.CFB8, dek, b, iv);
        assertArrayEquals(testData01, b);
        assertArrayEquals(testData01, iv);
    }

    @Test
    public void testDecryptDataImplCFB8_16Bytes() throws Throwable {
        byte[] b = ISOUtil.hex2byte("6F5DF407E1691DB1B049507DB318D6E2");
        byte[] iv = new byte[8];
        b = jcesecmod.decryptDataImpl(CipherMode.CFB8, dek, b, iv);
        assertArrayEquals(testData02, b);
        assertArrayEquals(testData01, iv);
    }

    @Test
    public void testDecryptDataImplCFB64_8Bytes() throws Throwable {
        byte[] b = ISOUtil.hex2byte("6FA0EA8C194EDCFC");
        byte[] iv = new byte[8];
        b = jcesecmod.decryptDataImpl(CipherMode.CFB64, dek, b, iv);
        assertArrayEquals(testData01, b);
        assertArrayEquals(testData01, iv);
    }

    @Test
    public void testDecryptDataImplCFB64_16Bytes() throws Throwable {
        byte[] b = ISOUtil.hex2byte("6FA0EA8C194EDCFCC5028844E9D2FADF");
        byte[] iv = new byte[8];
        b = jcesecmod.decryptDataImpl(CipherMode.CFB64, dek, b, iv);
        assertArrayEquals(testData02, b);
        assertArrayEquals(testData01, iv);
    }

    @Test
    public void translateKeySchemeImpl_NULS() throws Throwable {
        assertThrows(SMException.class, () -> {
            jcesecmod.translateKeySchemeImpl(null, null);
        });
    }

    @Test
    public void translateKeySchemeImpl_NullKey() throws Throwable {
        assertThrows(SMException.class, () -> {
            jcesecmod.translateKeySchemeImpl(null, KeyScheme.U);
        });
    }

    @Test
    public void translateKeySchemeImpl_NullKeyScheme() throws Throwable {
        assertThrows(SMException.class, () -> {
            jcesecmod.translateKeySchemeImpl(zpk, null);
        });
    }

    @Test
    public void translateKeySchemeImpl_Same() throws Throwable {
        SecureDESKey conv = jcesecmod.translateKeySchemeImpl(zpk, KeyScheme.U);
        assertEquals(zpk.getKeyLength(), conv.getKeyLength());
        assertEquals(zpk.getKeyType(), conv.getKeyType());
        assertArrayEquals(zpk.getKeyCheckValue(), conv.getKeyCheckValue());
        assertEquals(KeyScheme.U, zpk.getScheme());
        assertEquals(zpk.getVariant(), zpk.getVariant());
    }

    @Test
    public void translateKeySchemeImpl_Convert() throws Throwable {
        SecureDESKey pvk = new SecureDESKey(SMAdapter.LENGTH_DES3_2KEY
          ,SMAdapter.TYPE_PVK+":0X","141E1DA3D2D7F3F4141E1DA3D2D7F3F4", "6FB1C8");

        SecureDESKey conv = jcesecmod.translateKeySchemeImpl(pvk, KeyScheme.U);
        assertEquals(pvk.getKeyLength(), conv.getKeyLength());
        assertEquals(SMAdapter.TYPE_PVK+":0U", conv.getKeyType());
        assertArrayEquals(pvk.getKeyCheckValue(), conv.getKeyCheckValue());
        assertEquals(KeyScheme.U, conv.getScheme());
        assertEquals(pvk.getVariant(), conv.getVariant());
        //TPK and ZPK uses same encription variant
        assertArrayEquals(tpk.getKeyBytes(), conv.getKeyBytes());
    }

    @Test
    public void testFormKeyFromClearComponent() throws Throwable {
        SecureDESKey sdk = jcesecmod
          .formKEYfromThreeClearComponents((short) 128,
            "ZPK",
            "E09B073B4007541FAB76B04370451031",
            "4CBF5D51EA8525EF045EFED6E386D9D9",
            "00000000000000000000000000000000");
        assertArrayEquals(ISOUtil.hex2byte("40D522"), sdk.getKeyCheckValue(), "1: KeyCheck was " + ISOUtil.hexString(sdk.getKeyCheckValue()));

        sdk = jcesecmod
          .formKEYfromClearComponents((short) 128,
            "ZPK",
            "E09B073B4007541FAB76B04370451031",
            "4CBF5D51EA8525EF045EFED6E386D9D9",
            "00000000000000000000000000000000");
        assertArrayEquals(ISOUtil.hex2byte("40D522"), sdk.getKeyCheckValue(), "2: KeyCheck was " + ISOUtil.hexString(sdk.getKeyCheckValue()));

        sdk = jcesecmod
          .formKEYfromClearComponents((short) 128,
            "ZPK",
            "E09B073B4007541FAB76B04370451031",
            "4CBF5D51EA8525EF045EFED6E386D9D9");
        assertArrayEquals(ISOUtil.hex2byte("40D522"), sdk.getKeyCheckValue(), "3: KeyCheck was " + ISOUtil.hexString(sdk.getKeyCheckValue()));
    }

    @Test
    public void testDebugPropertyEnablesLogging() throws Exception {
        JCESecurityModule module = new JCESecurityModule();
        Configuration cfg = new SimpleConfiguration();

        File tempLmk = File.createTempFile("test-lmk", ".lmk");
        tempLmk.deleteOnExit();

        cfg.put("lmk", tempLmk.getAbsolutePath());
        cfg.put("rebuildlmk", "true");
        cfg.put("debug", "true");


        module.setConfiguration(cfg);

        Logger logger = new Logger();
        LogListener listener = mock(LogListener.class);
        logger.addListener(listener);
        module.setLogger(logger, "test-realm");

        // Generate a key to trigger logging
        module.generateKey((short) 128, "ZPK");

        verify(listener, times(1)).log(any(LogEvent.class));
    }

    @Test
    public void testCalculateKeyCheckValue_3DES_StandardAlgorithm() throws Throwable {
        byte[] clearKey = ISOUtil.hex2byte("0123456789ABCDEFFEDCBA9876543210");
        java.security.Key key = jcesecmod.jceHandler
                .formDESKey(SMAdapter.LENGTH_DES3_2KEY, clearKey);

        byte[] kcv = jcesecmod.calculateKeyCheckValue(key);

        assertEquals(3, kcv.length);

        byte[] expected = java.util.Arrays.copyOfRange(
                jcesecmod.jceHandler.encryptData(new byte[8], key), 0, 3);
        assertArrayEquals(expected, kcv);
    }

    @Test
    public void testDeriveICCMasterKey_OptionA_MatchesInternalDerivation() throws Throwable {
        // accountNoA = "1234567890123456" (16 digits), psn = "00"
        // formatPANPSNOptionA: preparePANPSN("1234567890123456", "00") = hex2byte("123456789012345600")
        // = 9 bytes, then last 8 bytes = "3456789012345600"
        byte[] expectedPanpsn = ISOUtil.hex2byte("3456789012345600");
        java.security.Key clearIMK = jcesecmod.decryptFromLMK(imkac);
        java.security.Key expectedClearIcc = jcesecmod.deriveICCMasterKey(clearIMK, expectedPanpsn);
        byte[] expectedBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, expectedClearIcc);

        EMVDerivedKey<SecureDESKey> result = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        java.security.Key actualClearIcc = jcesecmod.decryptFromLMK(result.key());
        byte[] actualBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, actualClearIcc);

        assertArrayEquals(expectedBytes, actualBytes);
    }

    @Test
    public void testDeriveICCMasterKey_PreservesIMKMetadata() throws Throwable {
        EMVDerivedKey<SecureDESKey> result = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        assertEquals(imkac.getKeyType(), result.key().getKeyType());
        assertEquals(imkac.getKeyLength(), result.key().getKeyLength());
    }

    @Test
    public void testDeriveICCMasterKey_KCVIsThreeBytes() throws Throwable {
        EMVDerivedKey<SecureDESKey> result = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        assertNotNull(result.kcv());
        assertEquals(3, result.kcv().length);
        assertArrayEquals(result.kcv(), result.key().getKeyCheckValue());
    }

    @Test
    public void testDeriveICCMasterKey_Deterministic() throws Throwable {
        EMVDerivedKey<SecureDESKey> a = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        EMVDerivedKey<SecureDESKey> b = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        assertArrayEquals(a.kcv(), b.kcv());
        assertArrayEquals(a.key().getKeyBytes(), b.key().getKeyBytes());
    }

    @Test
    public void testDeriveICCMasterKey_NullMKDMDefaultsToOptionA() throws Throwable {
        EMVDerivedKey<SecureDESKey> withNull = jcesecmod.deriveICCMasterKey(
                null, imkac, accountNoA, accountNoA_CSN);
        EMVDerivedKey<SecureDESKey> withOptionA = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        assertArrayEquals(withNull.kcv(), withOptionA.kcv());
        assertArrayEquals(withNull.key().getKeyBytes(), withOptionA.key().getKeyBytes());
    }

    @Test
    public void testDeriveICCMasterKey_OptionB_LongPAN_StructurallyValid() throws Throwable {
        String longPan = "1234567890123456789"; // 19 digits — triggers OPTION_B SHA-1 path
        EMVDerivedKey<SecureDESKey> result = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_B, imkac, longPan, "00");
        assertNotNull(result.key());
        assertEquals(SMAdapter.LENGTH_DES3_2KEY, result.key().getKeyLength());
        assertEquals(3, result.kcv().length);

        // OPTION_B with a long PAN should produce a different ICC MK than OPTION_A
        // with the (short) accountNoA — basic sanity that the path actually ran.
        EMVDerivedKey<SecureDESKey> optionA = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        assertFalse(java.util.Arrays.equals(result.kcv(), optionA.kcv()));
    }

    @Test
    public void testDeriveICCMasterKey_NullPAN_Throws() throws Throwable {
        assertThrows(Exception.class, () -> {
            jcesecmod.deriveICCMasterKey(MKDMethod.OPTION_A, imkac, null, accountNoA_CSN);
        });
    }

    @Test
    public void testDeriveEMVSessionKey_VSDC_ReturnsICCMasterKeyUnchanged() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveEMVSessionKey(
                SKDMethod.VSDC, iccMk.key(), etd.getATC(), null);
        // VSDC has no session-key derivation; session key == ICC MK
        assertArrayEquals(iccMk.kcv(), session.kcv());
        assertArrayEquals(iccMk.key().getKeyBytes(), session.key().getKeyBytes());
    }

    @Test
    public void testDeriveEMVSessionKey_EMV_CSKD_MatchesInternalDerivation() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);

        // Independent computation via the existing internal path
        java.security.Key clearIcc = jcesecmod.decryptFromLMK(iccMk.key());
        java.security.Key expectedClearSk = jcesecmod.deriveCommonSK_AC(clearIcc, etd.getATC());
        byte[] expectedBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, expectedClearSk);

        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveEMVSessionKey(
                SKDMethod.EMV_CSKD, iccMk.key(), etd.getATC(), null);
        java.security.Key actualClearSk = jcesecmod.decryptFromLMK(session.key());
        byte[] actualBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, actualClearSk);

        assertArrayEquals(expectedBytes, actualBytes);
    }

    @Test
    public void testDeriveEMVSessionKey_MCHIP_MatchesInternalDerivation() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);

        // Independent computation via the existing internal path
        java.security.Key clearIcc = jcesecmod.decryptFromLMK(iccMk.key());
        java.security.Key expectedClearSk = jcesecmod.deriveSK_MK(
                clearIcc, etd.getATC(), etd.getUPN());
        byte[] expectedBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, expectedClearSk);

        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveEMVSessionKey(
                SKDMethod.MCHIP, iccMk.key(), etd.getATC(), etd.getUPN());
        java.security.Key actualClearSk = jcesecmod.decryptFromLMK(session.key());
        byte[] actualBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, actualClearSk);

        assertArrayEquals(expectedBytes, actualBytes);
    }

    @Test
    public void testDeriveEMVSessionKey_Deterministic() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        EMVDerivedKey<SecureDESKey> a = jcesecmod.deriveEMVSessionKey(
                SKDMethod.EMV_CSKD, iccMk.key(), etd.getATC(), null);
        EMVDerivedKey<SecureDESKey> b = jcesecmod.deriveEMVSessionKey(
                SKDMethod.EMV_CSKD, iccMk.key(), etd.getATC(), null);
        assertArrayEquals(a.kcv(), b.kcv());
        assertArrayEquals(a.key().getKeyBytes(), b.key().getKeyBytes());
    }

    @Test
    public void testDeriveEMVSessionKey_PreservesICCKeyTypeAndLength() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveEMVSessionKey(
                SKDMethod.EMV_CSKD, iccMk.key(), etd.getATC(), null);
        assertEquals(iccMk.key().getKeyType(), session.key().getKeyType());
        assertEquals(iccMk.key().getKeyLength(), session.key().getKeyLength());
    }

    @Test
    public void testDeriveEMVSessionKey_KCVIsThreeBytes() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveEMVSessionKey(
                SKDMethod.MCHIP, iccMk.key(), etd.getATC(), etd.getUPN());
        assertNotNull(session.kcv());
        assertEquals(3, session.kcv().length);
        assertArrayEquals(session.kcv(), session.key().getKeyCheckValue());
    }

    @Test
    public void testDeriveEMVSessionKey_RejectsUnsupportedSKD() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        assertThrows(SMException.class, () -> {
            jcesecmod.deriveEMVSessionKey(
                    SKDMethod.AEPIS_V40, iccMk.key(), etd.getATC(), null);
        });
    }

    @Test
    public void testGenerateARPCDirect_VSDC_M1() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        byte[] arqc = ISOUtil.hex2byte("26C8A1042D1CAF3E");
        byte[] arc  = ISOUtil.hex2byte("3030");
        byte[] expectedArpc = ISOUtil.hex2byte("98DE7C7B3D80A831");
        // VSDC: ARPC computed with the ICC MK directly (no session derivation)
        byte[] result = jcesecmod.generateARPC(iccMk.key(), arqc,
                ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(expectedArpc, result);
    }

    @Test
    public void testGenerateARPCDirect_MCHIP_M1() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        byte[] arqc = ISOUtil.hex2byte("AC8074C9E62EE6EF");
        byte[] arc  = ISOUtil.hex2byte("0012");
        byte[] expectedArpc = ISOUtil.hex2byte("5B5B712F9A644774");
        // MCHIP: ARPC computed with the ICC MK directly (no ARPC-session derivation)
        byte[] result = jcesecmod.generateARPC(iccMk.key(), arqc,
                ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(expectedArpc, result);
    }

    @Test
    public void testGenerateARPCDirect_CSKD_M1() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveEMVSessionKey(
                SKDMethod.EMV_CSKD, iccMk.key(), etd.getATC(), null);
        byte[] arqc = ISOUtil.hex2byte("55BE45DD2C9E0CBF");
        byte[] arc  = ISOUtil.hex2byte("0012");
        byte[] expectedArpc = ISOUtil.hex2byte("01BAE8DE6A0DE9E0");
        byte[] result = jcesecmod.generateARPC(session.key(), arqc,
                ARPCMethod.METHOD_1, arc, null);
        assertArrayEquals(expectedArpc, result);
    }

    @Test
    public void testGenerateARPCDirect_CSKD_M2() throws Throwable {
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveEMVSessionKey(
                SKDMethod.EMV_CSKD, iccMk.key(), etd.getATC(), null);
        byte[] arqc = ISOUtil.hex2byte("55BE45DD2C9E0CBF");
        byte[] csu  = ISOUtil.hex2byte("00120000");
        byte[] expectedArpc = ISOUtil.hex2byte("B4C698B6");
        byte[] result = jcesecmod.generateARPC(session.key(), arqc,
                ARPCMethod.METHOD_2, csu, null);
        assertArrayEquals(expectedArpc, result);
    }

    @Test
    public void testGenerateARPCDirect_VSDC_M2_Succeeds_NoConstraint() throws Throwable {
        // The master-key-based generateARPC rejects VSDC + METHOD_2 via
        // constraintARPCM (see testGenerateARPCImpl_VSDC_M2). The direct
        // overload deliberately drops that constraint — the math runs and
        // returns a 4-byte ARPC. This test pins that behaviour and verifies
        // the result is self-consistent with calculateARPC on the same key.
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        byte[] arqc = ISOUtil.hex2byte("26C8A1042D1CAF3E");
        byte[] csu  = ISOUtil.hex2byte("00120000");
        byte[] result = jcesecmod.generateARPC(iccMk.key(), arqc,
                ARPCMethod.METHOD_2, csu, null);
        assertEquals(4, result.length);
        byte[] expected = jcesecmod.calculateARPC(
                jcesecmod.decryptFromLMK(iccMk.key()), arqc,
                ARPCMethod.METHOD_2, csu, null);
        assertArrayEquals(expected, result);
    }

    @Test
    public void testGenerateARPCDirect_MCHIP_M2_Succeeds_NoConstraint() throws Throwable {
        // MCHIP + METHOD_2 also rejected by the master-key path; allowed
        // here. Self-consistency check.
        EMVDerivedKey<SecureDESKey> iccMk = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        byte[] arqc = ISOUtil.hex2byte("AC8074C9E62EE6EF");
        byte[] csu  = ISOUtil.hex2byte("00120000");
        byte[] result = jcesecmod.generateARPC(iccMk.key(), arqc,
                ARPCMethod.METHOD_2, csu, null);
        assertEquals(4, result.length);
        byte[] expected = jcesecmod.calculateARPC(
                jcesecmod.decryptFromLMK(iccMk.key()), arqc,
                ARPCMethod.METHOD_2, csu, null);
        assertArrayEquals(expected, result);
    }

    @Test
    public void testDeriveSecureMessagingSessionKey_VSDC_SMI_MatchesInternalDerivation() throws Throwable {
        // OPTION_A panpsn for accountNoA + "00" = last 8 bytes of hex("123456789012345600")
        byte[] panpsn = ISOUtil.hex2byte("3456789012345600");
        java.security.Key clearImk  = jcesecmod.decryptFromLMK(imksmi);
        java.security.Key clearMksmi = jcesecmod.deriveICCMasterKey(clearImk, panpsn);
        java.security.Key expectedClearSk = jcesecmod.deriveSK_VISA(clearMksmi, atc01);
        byte[] expectedBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, expectedClearSk);

        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.VSDC, imksmi,
                accountNoA, accountNoA_CSN, atc01, null);
        java.security.Key actualClearSk = jcesecmod.decryptFromLMK(session.key());
        byte[] actualBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, actualClearSk);

        assertArrayEquals(expectedBytes, actualBytes);
    }

    @Test
    public void testDeriveSecureMessagingSessionKey_MCHIP_SMI_MatchesInternalDerivation() throws Throwable {
        byte[] panpsn = ISOUtil.hex2byte("3456789012345600");
        java.security.Key clearImk  = jcesecmod.decryptFromLMK(imksmi);
        java.security.Key clearMksmi = jcesecmod.deriveICCMasterKey(clearImk, panpsn);
        java.security.Key expectedClearSk = jcesecmod.deriveCommonSK_SM(clearMksmi, arqc01);
        byte[] expectedBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, expectedClearSk);

        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.MCHIP, imksmi,
                accountNoA, accountNoA_CSN, null, arqc01);
        java.security.Key actualClearSk = jcesecmod.decryptFromLMK(session.key());
        byte[] actualBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, actualClearSk);

        assertArrayEquals(expectedBytes, actualBytes);
    }

    @Test
    public void testDeriveSecureMessagingSessionKey_CSKD_SMI_MatchesInternalDerivation() throws Throwable {
        // MCHIP and EMV_CSKD share the same SM derivation algorithm (deriveCommonSK_SM)
        byte[] panpsn = ISOUtil.hex2byte("3456789012345600");
        java.security.Key clearImk  = jcesecmod.decryptFromLMK(imksmi);
        java.security.Key clearMksmi = jcesecmod.deriveICCMasterKey(clearImk, panpsn);
        java.security.Key expectedClearSk = jcesecmod.deriveCommonSK_SM(clearMksmi, arqc01);
        byte[] expectedBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, expectedClearSk);

        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.EMV_CSKD, imksmi,
                accountNoA, accountNoA_CSN, null, arqc01);
        java.security.Key actualClearSk = jcesecmod.decryptFromLMK(session.key());
        byte[] actualBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, actualClearSk);

        assertArrayEquals(expectedBytes, actualBytes);
    }

    @Test
    public void testDeriveSecureMessagingSessionKey_VSDC_SMC_MatchesInternalDerivation() throws Throwable {
        // Same algorithm as SMI, but starting from IMK-SMC; result inherits SMC keyType.
        byte[] panpsn = ISOUtil.hex2byte("3456789012345600");
        java.security.Key clearImk  = jcesecmod.decryptFromLMK(imksmc);
        java.security.Key clearMksmc = jcesecmod.deriveICCMasterKey(clearImk, panpsn);
        java.security.Key expectedClearSk = jcesecmod.deriveSK_VISA(clearMksmc, atc01);
        byte[] expectedBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, expectedClearSk);

        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.VSDC, imksmc,
                accountNoA, accountNoA_CSN, atc01, null);
        java.security.Key actualClearSk = jcesecmod.decryptFromLMK(session.key());
        byte[] actualBytes = jcesecmod.jceHandler
                .extractDESKeyMaterial(SMAdapter.LENGTH_DES3_2KEY, actualClearSk);

        assertArrayEquals(expectedBytes, actualBytes);
        // Family carries through: SMC IMK -> SMC session key
        assertEquals(imksmc.getKeyType(), session.key().getKeyType());
    }

    @Test
    public void testDeriveSecureMessagingSessionKey_Deterministic() throws Throwable {
        EMVDerivedKey<SecureDESKey> a = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.MCHIP, imksmi,
                accountNoA, accountNoA_CSN, null, arqc01);
        EMVDerivedKey<SecureDESKey> b = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.MCHIP, imksmi,
                accountNoA, accountNoA_CSN, null, arqc01);
        assertArrayEquals(a.kcv(), b.kcv());
        assertArrayEquals(a.key().getKeyBytes(), b.key().getKeyBytes());
    }

    @Test
    public void testDeriveSecureMessagingSessionKey_PreservesIMKMetadata() throws Throwable {
        EMVDerivedKey<SecureDESKey> session = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.MCHIP, imksmi,
                accountNoA, accountNoA_CSN, null, arqc01);
        assertEquals(imksmi.getKeyType(), session.key().getKeyType());
        assertEquals(imksmi.getKeyLength(), session.key().getKeyLength());
        assertEquals(3, session.kcv().length);
    }

    @Test
    public void testDeriveSecureMessagingSessionKey_RejectsUnsupportedSKD() throws Throwable {
        assertThrows(SMException.class, () -> {
            jcesecmod.deriveSecureMessagingSessionKey(
                    MKDMethod.OPTION_A, SKDMethod.AEPIS_V40, imksmi,
                    accountNoA, accountNoA_CSN, atc01, arqc01);
        });
    }

    @Test
    public void testGenerateSM_MACDirect_MCHIP_LongData() throws Throwable {
        // Derive SK-SMI via PR 7 with MCHIP + arqc01
        EMVDerivedKey<SecureDESKey> skSmi = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.MCHIP, imksmi,
                accountNoA, accountNoA_CSN, null, arqc01);

        byte[] data = ISOUtil.hex2byte("1122334455667788");
        byte[] apdu = ISOUtil.concat(apdu01, atc01);
        apdu = ISOUtil.concat(apdu, arqc01);
        apdu = ISOUtil.concat(apdu, data);

        byte[] mac = jcesecmod.generateSM_MAC(skSmi.key(), apdu);
        assertArrayEquals(ISOUtil.hex2byte("217CF53EA0E7C327"), mac);
    }

    @Test
    public void testGenerateSM_MACDirect_MCHIP_ShortData() throws Throwable {
        EMVDerivedKey<SecureDESKey> skSmi = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.MCHIP, imksmi,
                accountNoA, accountNoA_CSN, null, arqc01);

        byte[] data = ISOUtil.hex2byte("11");
        byte[] apdu = ISOUtil.concat(apdu01, atc01);
        apdu = ISOUtil.concat(apdu, arqc01);
        apdu = ISOUtil.concat(apdu, data);

        byte[] mac = jcesecmod.generateSM_MAC(skSmi.key(), apdu);
        assertArrayEquals(ISOUtil.hex2byte("5E14A5A5C4B98C0C"), mac);
    }

    @Test
    public void testGenerateSM_MACDirect_VSDC_LongData() throws Throwable {
        EMVDerivedKey<SecureDESKey> skSmi = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.VSDC, imksmi,
                accountNoA, accountNoA_CSN, atc01, null);

        byte[] data = ISOUtil.hex2byte("1122334455667788");
        byte[] apdu = ISOUtil.concat(apdu01, atc01);
        apdu = ISOUtil.concat(apdu, arqc01);
        apdu = ISOUtil.concat(apdu, data);

        byte[] mac = jcesecmod.generateSM_MAC(skSmi.key(), apdu);
        assertArrayEquals(ISOUtil.hex2byte("E218CC0B7FEC6876"), mac);
    }

    @Test
    public void testGenerateSM_MACDirect_VSDC_ShortData() throws Throwable {
        EMVDerivedKey<SecureDESKey> skSmi = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.VSDC, imksmi,
                accountNoA, accountNoA_CSN, atc01, null);

        byte[] data = ISOUtil.hex2byte("11");
        byte[] apdu = ISOUtil.concat(apdu01, atc01);
        apdu = ISOUtil.concat(apdu, arqc01);
        apdu = ISOUtil.concat(apdu, data);

        byte[] mac = jcesecmod.generateSM_MAC(skSmi.key(), apdu);
        assertArrayEquals(ISOUtil.hex2byte("C1F2C04136BD48E6"), mac);
    }

    @Test
    public void testGenerateSM_MACDirect_Deterministic() throws Throwable {
        EMVDerivedKey<SecureDESKey> skSmi = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.MCHIP, imksmi,
                accountNoA, accountNoA_CSN, null, arqc01);
        byte[] data = ISOUtil.hex2byte("1122334455667788");
        byte[] a = jcesecmod.generateSM_MAC(skSmi.key(), data);
        byte[] b = jcesecmod.generateSM_MAC(skSmi.key(), data);
        assertArrayEquals(a, b);
        assertEquals(8, a.length);
    }

    @Test
    public void testEncryptSecureMessagingPIN_MCHIP_Format34_MatchesIntegrated() throws Throwable {
        // Mirrors testTranslatePINGenerateSM_MACImpl1: MCHIP + FORMAT34, no UDK, no current PIN.
        EMVDerivedKey<SecureDESKey> skSmc = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.MCHIP, imksmc,
                accountNoA, accountNoA_CSN, null, arqc01);

        EncryptedPIN result = jcesecmod.encryptSecureMessagingPIN(
                skSmc.key(), pinUnderZPK, zpk, SMAdapter.FORMAT34,
                PaddingMethod.MCHIP, null, null);

        EncryptedPIN expected = new EncryptedPIN("F473D25D9B478970", SMAdapter.FORMAT34, accountNoA);
        assertArrayEquals(expected.getPINBlock(), result.getPINBlock());
        assertEquals(SMAdapter.FORMAT34, result.getPINBlockFormat());
    }

    @Test
    public void testEncryptSecureMessagingPIN_CSKD_Format41_MatchesIntegrated() throws Throwable {
        // Mirrors testTranslatePINGenerateSM_MACImpl2: EMV_CSKD + FORMAT41,
        // CCD padding (the SKDMethod auto-derive); requires UDK-AC.
        EMVDerivedKey<SecureDESKey> skSmc = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.EMV_CSKD, imksmc,
                accountNoA, accountNoA_CSN, null, arqc01);
        EMVDerivedKey<SecureDESKey> udkAc = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);

        EncryptedPIN result = jcesecmod.encryptSecureMessagingPIN(
                skSmc.key(), pinUnderZPK, zpk, SMAdapter.FORMAT41,
                PaddingMethod.CCD, null, udkAc.key());

        EncryptedPIN expected = new EncryptedPIN("E60663E4B11CDB2DE4667CC9433384B4",
                SMAdapter.FORMAT41, accountNoA);
        assertArrayEquals(expected.getPINBlock(), result.getPINBlock());
        assertEquals(SMAdapter.FORMAT41, result.getPINBlockFormat());
    }

    @Test
    public void testEncryptSecureMessagingPIN_VSDC_Format42_WithCurrentPIN_MatchesIntegrated() throws Throwable {
        // Mirrors testTranslatePINGenerateSM_MACImpl6: VSDC + FORMAT42, requires
        // both currentPIN and UDK-AC. VSDC SKDMethod auto-derives VSDC padding.
        EMVDerivedKey<SecureDESKey> skSmc = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.VSDC, imksmc,
                accountNoA, accountNoA_CSN, atc01, null);
        EMVDerivedKey<SecureDESKey> udkAc = jcesecmod.deriveICCMasterKey(
                MKDMethod.OPTION_A, imkac, accountNoA, accountNoA_CSN);
        EncryptedPIN oldPin = new EncryptedPIN("33BADC0F07C6FB29",
                SMAdapter.FORMAT01, accountNoA);

        EncryptedPIN result = jcesecmod.encryptSecureMessagingPIN(
                skSmc.key(), pinUnderZPK, zpk, SMAdapter.FORMAT42,
                PaddingMethod.VSDC, oldPin, udkAc.key());

        EncryptedPIN expected = new EncryptedPIN("74253653C81CE99140C47C0F7C572473",
                SMAdapter.FORMAT42, accountNoA);
        assertArrayEquals(expected.getPINBlock(), result.getPINBlock());
        assertEquals(SMAdapter.FORMAT42, result.getPINBlockFormat());
    }

    @Test
    public void testEncryptSecureMessagingPIN_NullPaddingDefaultsToMCHIP() throws Throwable {
        EMVDerivedKey<SecureDESKey> skSmc = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.MCHIP, imksmc,
                accountNoA, accountNoA_CSN, null, arqc01);

        EncryptedPIN withNull = jcesecmod.encryptSecureMessagingPIN(
                skSmc.key(), pinUnderZPK, zpk, SMAdapter.FORMAT34,
                null, null, null);
        EncryptedPIN withMCHIP = jcesecmod.encryptSecureMessagingPIN(
                skSmc.key(), pinUnderZPK, zpk, SMAdapter.FORMAT34,
                PaddingMethod.MCHIP, null, null);

        assertArrayEquals(withMCHIP.getPINBlock(), withNull.getPINBlock());
    }

    @Test
    public void testEncryptSecureMessagingPIN_Deterministic() throws Throwable {
        EMVDerivedKey<SecureDESKey> skSmc = jcesecmod.deriveSecureMessagingSessionKey(
                MKDMethod.OPTION_A, SKDMethod.MCHIP, imksmc,
                accountNoA, accountNoA_CSN, null, arqc01);

        EncryptedPIN a = jcesecmod.encryptSecureMessagingPIN(
                skSmc.key(), pinUnderZPK, zpk, SMAdapter.FORMAT34,
                PaddingMethod.MCHIP, null, null);
        EncryptedPIN b = jcesecmod.encryptSecureMessagingPIN(
                skSmc.key(), pinUnderZPK, zpk, SMAdapter.FORMAT34,
                PaddingMethod.MCHIP, null, null);

        assertArrayEquals(a.getPINBlock(), b.getPINBlock());
    }

    // ----------------------------------------------------------------------
    // PR 9 — Recover Issuer Public Key (EMV 4.4 Book 2 §6)
    // ----------------------------------------------------------------------
    //
    // Test strategy: hand-construct a synthetic CA+issuer RSA setup, build
    // an Issuer Public Key Certificate by signing a known payload with the
    // CA private key, then recover with the new public method. Tests use a
    // mutator helper to corrupt one byte/field at a time for negative cases.

    private static final int    PR9_NCA   = 128;          // 1024-bit CA modulus
    private static final int    PR9_NI    = 96;           //  768-bit issuer modulus
    private static final String PR9_PAN   = "12345678901234";
    private static final byte[] PR9_ISSUER_ID  = ISOUtil.hex2byte("12345678");
    private static final byte[] PR9_EXP_FUTURE = ISOUtil.hex2byte("1231");   // Dec 2031
    private static final byte[] PR9_EXP_PAST   = ISOUtil.hex2byte("0101");   // Jan 2001
    private static final byte[] PR9_SERIAL     = ISOUtil.hex2byte("000001");

    private static java.math.BigInteger pr9CaN, pr9CaE, pr9CaD;
    private static java.math.BigInteger pr9IssuerN;
    private static byte[] pr9CaModulus, pr9CaExponent;
    private static byte[] pr9IssuerExp;
    private static byte[] pr9IssuerModulus;
    private static EMVCAPublicKey pr9CaPublicKey;
    private static byte[] pr9HappyCert;
    private static byte[] pr9HappyRemainder;

    @BeforeAll
    public static void setUpPR9Fixtures() throws Exception {
        java.security.KeyPairGenerator kpg = java.security.KeyPairGenerator.getInstance("RSA");

        // CA keypair (1024 bits)
        kpg.initialize(1024);
        java.security.KeyPair caKp = kpg.generateKeyPair();
        pr9CaN = ((java.security.interfaces.RSAPublicKey)  caKp.getPublic()).getModulus();
        pr9CaE = ((java.security.interfaces.RSAPublicKey)  caKp.getPublic()).getPublicExponent();
        pr9CaD = ((java.security.interfaces.RSAPrivateKey) caKp.getPrivate()).getPrivateExponent();

        // Issuer keypair (768 bits → 96-byte modulus, exceeds NCA-36=92, so remainder present)
        kpg.initialize(768);
        java.security.KeyPair issuerKp = kpg.generateKeyPair();
        pr9IssuerN = ((java.security.interfaces.RSAPublicKey) issuerKp.getPublic()).getModulus();
        java.math.BigInteger issuerE = ((java.security.interfaces.RSAPublicKey) issuerKp.getPublic()).getPublicExponent();
        // Capture issuer's public + private exponents for PR 10's ICC cert signing
        pr10IssuerE = issuerE;
        pr10IssuerD = ((java.security.interfaces.RSAPrivateKey) issuerKp.getPrivate()).getPrivateExponent();

        pr9CaModulus  = bigIntToFixed(pr9CaN, PR9_NCA);
        pr9CaExponent = trimLeadingZeros(pr9CaE.toByteArray());
        pr9IssuerModulus = bigIntToFixed(pr9IssuerN, PR9_NI);
        pr9IssuerExp     = trimLeadingZeros(issuerE.toByteArray());

        pr9CaPublicKey = new EMVCAPublicKey(
                ISOUtil.hex2byte("A000000003"), (byte) 0x07,
                pr9CaModulus, pr9CaExponent,
                (byte) 0x01, (byte) 0x01);

        // Build and sign the canonical "happy" cert.
        byte[] payload = buildPayload(PR9_ISSUER_ID, PR9_EXP_FUTURE, PR9_SERIAL,
                (byte) 0x01, (byte) 0x01, pr9IssuerModulus, pr9IssuerExp);
        pr9HappyCert = signWithCA(payload);
        pr9HappyRemainder = java.util.Arrays.copyOfRange(pr9IssuerModulus, PR9_NCA - 36, PR9_NI);

        // PR 10 fixtures continue here so JUnit 5's non-deterministic
        // @BeforeAll ordering can't leave pr10IssuerD null when
        // signWithIssuer runs.
        setUpPR10Fixtures(kpg);
    }

    private static byte[] buildPayload(byte[] issuerId, byte[] expDate, byte[] serial,
            byte hashAlg, byte pkAlg, byte[] issuerModulus, byte[] issuerExp) throws Exception {
        return buildPayload(issuerId, expDate, serial, hashAlg, pkAlg,
                issuerModulus, issuerExp, (byte) 0xBB);
    }

    private static byte[] buildPayload(byte[] issuerId, byte[] expDate, byte[] serial,
            byte hashAlg, byte pkAlg, byte[] issuerModulus, byte[] issuerExp,
            byte padByte) throws Exception {
        int nca = PR9_NCA;
        int ni  = issuerModulus.length;
        int ipkInCert = Math.min(ni, nca - 36);
        byte[] payload = new byte[nca];
        payload[0] = (byte) 0x6A;
        payload[1] = (byte) 0x02;
        System.arraycopy(issuerId, 0, payload, 2, 4);
        System.arraycopy(expDate,  0, payload, 6, 2);
        System.arraycopy(serial,   0, payload, 8, 3);
        payload[11] = hashAlg;
        payload[12] = pkAlg;
        payload[13] = (byte) ni;
        payload[14] = (byte) issuerExp.length;
        System.arraycopy(issuerModulus, 0, payload, 15, ipkInCert);
        // 0xBB padding for ni < nca - 36 (not exercised in happy fixture, but support it)
        for (int i = 15 + ipkInCert; i < nca - 21; i++) payload[i] = padByte;
        // SHA-1 over payload[1..nca-22] || remainder || exponent
        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-1");
        sha.update(payload, 1, nca - 22);
        if (ni > ipkInCert)
            sha.update(issuerModulus, ipkInCert, ni - ipkInCert);
        sha.update(issuerExp);
        System.arraycopy(sha.digest(), 0, payload, nca - 21, 20);
        payload[nca - 1] = (byte) 0xBC;
        return payload;
    }

    private static byte[] signWithCA(byte[] payload) {
        java.math.BigInteger m = new java.math.BigInteger(1, payload);
        java.math.BigInteger s = m.modPow(pr9CaD, pr9CaN);
        return bigIntToFixed(s, payload.length);
    }

    /** Decrypt the happy-cert payload, apply the mutator, re-sign. */
    private static byte[] mutateAndSign(byte[] signedCert, java.util.function.Consumer<byte[]> mutator) {
        java.math.BigInteger sig = new java.math.BigInteger(1, signedCert);
        byte[] payload = bigIntToFixed(sig.modPow(pr9CaE, pr9CaN), signedCert.length);
        mutator.accept(payload);
        return signWithCA(payload);
    }

    private static byte[] bigIntToFixed(java.math.BigInteger value, int length) {
        byte[] raw = value.toByteArray();
        if (raw.length == length) return raw;
        byte[] out = new byte[length];
        if (raw.length > length)
            System.arraycopy(raw, raw.length - length, out, 0, length);
        else
            System.arraycopy(raw, 0, out, length - raw.length, raw.length);
        return out;
    }

    private static byte[] trimLeadingZeros(byte[] raw) {
        int s = 0;
        while (s < raw.length - 1 && raw[s] == 0) s++;
        return java.util.Arrays.copyOfRange(raw, s, raw.length);
    }

    @Test
    public void concurrentIssuerKeyRecovery() throws Exception {
        int workers = 8;
        CountDownLatch ready = new CountDownLatch(workers);
        Callable<Void> recover = () -> {
            ready.countDown();
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            for (int i = 0; i < 100; i++) {
                EMVIssuerPublicKey key = jcesecmod.recoverIssuerPublicKey(
                        pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
                assertArrayEquals(pr9IssuerModulus, key.modulus());
            }
            return null;
        };
        try (var pool = Executors.newFixedThreadPool(workers)) {
            for (var result : pool.invokeAll(java.util.Collections.nCopies(workers, recover)))
                result.get();
        }
    }

    @Test
    public void testRecoverIssuerPublicKey_HappyPath() throws Throwable {
        EMVIssuerPublicKey result = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        assertArrayEquals(PR9_ISSUER_ID,  result.issuerIdentifier());
        assertArrayEquals(PR9_EXP_FUTURE, result.expirationDate());
        assertArrayEquals(PR9_SERIAL,     result.serialNumber());
        assertArrayEquals(pr9IssuerModulus, result.modulus());
        assertArrayEquals(pr9IssuerExp,   result.exponent());
        assertEquals((byte) 0x01, result.hashAlgorithmIndicator());
        assertEquals((byte) 0x01, result.publicKeyAlgorithmIndicator());
    }

    @Test
    public void testRecoverIssuerPublicKey_NullPAN_SkipsIssuerIdCheck() throws Throwable {
        EMVIssuerPublicKey result = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, null);
        assertArrayEquals(PR9_ISSUER_ID, result.issuerIdentifier());
    }

    @Test
    public void testRecoverIssuerPublicKey_BadHeader_Throws() throws Throwable {
        byte[] bad = mutateAndSign(pr9HappyCert, p -> p[0] = (byte) 0x6B);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverIssuerPublicKey(pr9CaPublicKey, bad, pr9HappyRemainder,
                        pr9IssuerExp, PR9_PAN));
        assertTrue(ex.getMessage().toLowerCase().contains("header"),
                "expected 'header' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverIssuerPublicKey_BadFormat_Throws() throws Throwable {
        byte[] bad = mutateAndSign(pr9HappyCert, p -> p[1] = (byte) 0x03);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverIssuerPublicKey(pr9CaPublicKey, bad, pr9HappyRemainder,
                        pr9IssuerExp, PR9_PAN));
        assertTrue(ex.getMessage().toLowerCase().contains("certificate format"),
                "expected 'certificate format' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverIssuerPublicKey_BadTrailer_Throws() throws Throwable {
        byte[] bad = mutateAndSign(pr9HappyCert, p -> p[PR9_NCA - 1] = (byte) 0xBD);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverIssuerPublicKey(pr9CaPublicKey, bad, pr9HappyRemainder,
                        pr9IssuerExp, PR9_PAN));
        assertTrue(ex.getMessage().toLowerCase().contains("trailer"),
                "expected 'trailer' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverIssuerPublicKey_BadHash_Throws() throws Throwable {
        // Flip one bit inside the embedded hash (bytes nca-21..nca-2).
        byte[] bad = mutateAndSign(pr9HappyCert, p -> p[PR9_NCA - 10] ^= 0x01);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverIssuerPublicKey(pr9CaPublicKey, bad, pr9HappyRemainder,
                        pr9IssuerExp, PR9_PAN));
        assertTrue(ex.getMessage().toLowerCase().contains("hash"),
                "expected 'hash' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverIssuerPublicKey_BadPadding_Throws() throws Throwable {
        byte[] shortIssuerModulus = java.util.Arrays.copyOf(pr9IssuerModulus, 80);
        byte[] payload = buildPayload(PR9_ISSUER_ID, PR9_EXP_FUTURE, PR9_SERIAL,
                (byte) 0x01, (byte) 0x01, shortIssuerModulus, pr9IssuerExp, (byte) 0xBC);
        byte[] badPaddingCert = signWithCA(payload);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverIssuerPublicKey(pr9CaPublicKey, badPaddingCert, null,
                        pr9IssuerExp, PR9_PAN));
        assertTrue(ex.getMessage().toLowerCase().contains("pad pattern"),
                "expected 'pad pattern' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverIssuerPublicKey_UnsupportedHashAlgo_Throws() throws Throwable {
        byte[] bad = mutateAndSign(pr9HappyCert, p -> p[11] = (byte) 0x02);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverIssuerPublicKey(pr9CaPublicKey, bad, pr9HappyRemainder,
                        pr9IssuerExp, PR9_PAN));
        assertTrue(ex.getMessage().toLowerCase().contains("hash algorithm"),
                "expected 'hash algorithm' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverIssuerPublicKey_UnsupportedPKAlgo_Throws() throws Throwable {
        byte[] bad = mutateAndSign(pr9HappyCert, p -> p[12] = (byte) 0x02);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverIssuerPublicKey(pr9CaPublicKey, bad, pr9HappyRemainder,
                        pr9IssuerExp, PR9_PAN));
        assertTrue(ex.getMessage().toLowerCase().contains("public key algorithm"),
                "expected 'public key algorithm' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverIssuerPublicKey_ExpiredDate_Throws() throws Throwable {
        // Build a cert with expDate in January 2001 (long-expired) and sign it.
        byte[] payload = buildPayload(PR9_ISSUER_ID, PR9_EXP_PAST, PR9_SERIAL,
                (byte) 0x01, (byte) 0x01, pr9IssuerModulus, pr9IssuerExp);
        byte[] expiredCert = signWithCA(payload);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverIssuerPublicKey(pr9CaPublicKey, expiredCert, pr9HappyRemainder,
                        pr9IssuerExp, PR9_PAN));
        assertTrue(ex.getMessage().toLowerCase().contains("expired"),
                "expected 'expired' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverIssuerPublicKey_IssuerIdMismatch_Throws() throws Throwable {
        // Happy cert is fine; just pass a PAN that doesn't match issuer ID 12345678.
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverIssuerPublicKey(pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder,
                        pr9IssuerExp, "99990000123456"));
        assertTrue(ex.getMessage().toLowerCase().contains("issuer identifier"),
                "expected 'issuer identifier' in error: " + ex.getMessage());
    }

    // ----------------------------------------------------------------------
    // PR 10 — Recover ICC Public Key (EMV 4.4 Book 2 §6.4)
    // ----------------------------------------------------------------------
    //
    // Builds on the PR 9 CA + Issuer keypair fixture, adds a 512-bit ICC
    // keypair, constructs an ICC PK certificate signed with the issuer
    // private exponent, and recovers it via the full PR 9 → PR 10 chain.

    private static final byte[] PR10_APP_PAN_BCD = ISOUtil.hex2byte("12345678901234FFFFFF");
    private static final String PR10_APP_PAN_STR = "12345678901234";
    private static final byte[] PR10_SAD = ISOUtil.hex2byte(
            "70819F36020001821C90DEADBEEF1234ABCDEFFEDCBA0987654321");

    private static java.math.BigInteger pr10IssuerD;
    private static byte[] pr10IccModulus;
    private static byte[] pr10IccExp;
    private static byte[] pr10HappyCert;
    private static byte[] pr10HappyRemainder;  // empty for 512-bit ICC inside 768-bit issuer

    // Called from setUpPR9Fixtures (NOT a separate @BeforeAll method) to
    // guarantee setUpPR9Fixtures runs first; JUnit 5 does not order
    // multiple @BeforeAll methods deterministically.
    private static void setUpPR10Fixtures(java.security.KeyPairGenerator kpg) throws Exception {
        // ICC keypair: 512 bits → 64-byte modulus. NI = issuer modulus length
        // = 96 bytes, NI - 42 = 54 bytes "leftmost slot". A 512-bit (64-byte)
        // ICC modulus exceeds 54, so remainder = 64 - 54 = 10 bytes —
        // exercising the remainder path of the recovery routine.
        kpg.initialize(512);
        java.security.KeyPair iccKp = kpg.generateKeyPair();
        java.math.BigInteger iccN = ((java.security.interfaces.RSAPublicKey) iccKp.getPublic()).getModulus();
        java.math.BigInteger iccE = ((java.security.interfaces.RSAPublicKey) iccKp.getPublic()).getPublicExponent();
        // Capture ICC private + public exponents for PR 12 SDAD signing
        pr12IccD = ((java.security.interfaces.RSAPrivateKey) iccKp.getPrivate()).getPrivateExponent();
        pr12IccE = iccE;
        pr12IccN = iccN;

        pr10IccModulus = bigIntToFixed(iccN, 64);
        pr10IccExp     = trimLeadingZeros(iccE.toByteArray());

        byte[] payload = buildICCPayload(PR10_APP_PAN_BCD, PR9_EXP_FUTURE, PR9_SERIAL,
                (byte) 0x01, (byte) 0x01, pr10IccModulus, pr10IccExp, PR10_SAD);
        pr10HappyCert = signWithIssuer(payload);

        int nic = pr10IccModulus.length;      // 64
        int iccInCert = Math.min(nic, PR9_NI - 42);  // min(64, 54) = 54
        pr10HappyRemainder = java.util.Arrays.copyOfRange(pr10IccModulus, iccInCert, nic);

        // PR 12 follows here so JUnit 5's non-deterministic @BeforeAll
        // ordering can't observe a null pr12IccD when buildSDAD runs.
        setUpPR12Fixtures();
    }

    private static byte[] buildICCPayload(byte[] appPan, byte[] expDate, byte[] serial,
            byte hashAlg, byte pkAlg, byte[] iccModulus, byte[] iccExp,
            byte[] sad) throws Exception {
        return buildICCPayload(appPan, expDate, serial, hashAlg, pkAlg,
                iccModulus, iccExp, sad, (byte) 0xBB);
    }

    private static byte[] buildICCPayload(byte[] appPan, byte[] expDate, byte[] serial,
            byte hashAlg, byte pkAlg, byte[] iccModulus, byte[] iccExp,
            byte[] sad, byte padByte) throws Exception {
        int ni  = PR9_NI;
        int nic = iccModulus.length;
        int iccInCert = Math.min(nic, ni - 42);
        byte[] payload = new byte[ni];
        payload[0] = (byte) 0x6A;
        payload[1] = (byte) 0x04;
        System.arraycopy(appPan,  0, payload, 2,  10);
        System.arraycopy(expDate, 0, payload, 12, 2);
        System.arraycopy(serial,  0, payload, 14, 3);
        payload[17] = hashAlg;
        payload[18] = pkAlg;
        payload[19] = (byte) nic;
        payload[20] = (byte) iccExp.length;
        System.arraycopy(iccModulus, 0, payload, 21, iccInCert);
        for (int i = 21 + iccInCert; i < ni - 21; i++) payload[i] = padByte;
        // SHA-1 over payload[1..ni-22] || remainder || iccExp || sad
        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-1");
        sha.update(payload, 1, ni - 22);
        if (nic > iccInCert)
            sha.update(iccModulus, iccInCert, nic - iccInCert);
        sha.update(iccExp);
        if (sad != null && sad.length > 0) sha.update(sad);
        System.arraycopy(sha.digest(), 0, payload, ni - 21, 20);
        payload[ni - 1] = (byte) 0xBC;
        return payload;
    }

    private static byte[] signWithIssuer(byte[] payload) {
        java.math.BigInteger m = new java.math.BigInteger(1, payload);
        java.math.BigInteger s = m.modPow(pr10IssuerD, pr9IssuerN);
        return bigIntToFixed(s, payload.length);
    }

    private static byte[] mutateAndSignICC(byte[] signedCert, java.util.function.Consumer<byte[]> mutator) {
        // Decrypt under issuer public exponent, mutate, re-sign with issuer private exponent.
        java.math.BigInteger sig = new java.math.BigInteger(1, signedCert);
        byte[] payload = bigIntToFixed(sig.modPow(pr10IssuerE, pr9IssuerN), signedCert.length);
        mutator.accept(payload);
        return signWithIssuer(payload);
    }

    // Captured at PR 10 init so mutateAndSignICC can decrypt + re-sign.
    private static java.math.BigInteger pr10IssuerE;

    @Test
    public void testRecoverICCPublicKey_HappyPath() throws Throwable {
        // Chain: recover issuer first via PR 9, then recover ICC via PR 10.
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);

        EMVICCPublicKey result = jcesecmod.recoverICCPublicKey(
                issuer, pr10HappyCert, pr10HappyRemainder, pr10IccExp,
                PR10_SAD, PR10_APP_PAN_STR);

        assertArrayEquals(PR10_APP_PAN_BCD, result.applicationPan());
        assertArrayEquals(PR9_EXP_FUTURE,   result.expirationDate());
        assertArrayEquals(PR9_SERIAL,       result.serialNumber());
        assertArrayEquals(pr10IccModulus,   result.modulus());
        assertArrayEquals(pr10IccExp,       result.exponent());
        assertEquals((byte) 0x01, result.hashAlgorithmIndicator());
        assertEquals((byte) 0x01, result.publicKeyAlgorithmIndicator());
    }

    @Test
    public void testRecoverICCPublicKey_NullPAN_SkipsPanCheck() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        EMVICCPublicKey result = jcesecmod.recoverICCPublicKey(
                issuer, pr10HappyCert, pr10HappyRemainder, pr10IccExp, PR10_SAD, null);
        assertArrayEquals(PR10_APP_PAN_BCD, result.applicationPan());
    }

    @Test
    public void testRecoverICCPublicKey_BadHeader_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] bad = mutateAndSignICC(pr10HappyCert, p -> p[0] = (byte) 0x6B);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverICCPublicKey(issuer, bad, pr10HappyRemainder, pr10IccExp,
                        PR10_SAD, PR10_APP_PAN_STR));
        assertTrue(ex.getMessage().toLowerCase().contains("header"),
                "expected 'header' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverICCPublicKey_BadFormat_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        // 0x04 → 0x02 (issuer cert format used by mistake)
        byte[] bad = mutateAndSignICC(pr10HappyCert, p -> p[1] = (byte) 0x02);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverICCPublicKey(issuer, bad, pr10HappyRemainder, pr10IccExp,
                        PR10_SAD, PR10_APP_PAN_STR));
        assertTrue(ex.getMessage().toLowerCase().contains("certificate format"),
                "expected 'certificate format' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverICCPublicKey_BadTrailer_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] bad = mutateAndSignICC(pr10HappyCert, p -> p[PR9_NI - 1] = (byte) 0xBD);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverICCPublicKey(issuer, bad, pr10HappyRemainder, pr10IccExp,
                        PR10_SAD, PR10_APP_PAN_STR));
        assertTrue(ex.getMessage().toLowerCase().contains("trailer"),
                "expected 'trailer' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverICCPublicKey_BadHash_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        // Flip a bit in the embedded hash (bytes ni-21..ni-2).
        byte[] bad = mutateAndSignICC(pr10HappyCert, p -> p[PR9_NI - 10] ^= 0x01);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverICCPublicKey(issuer, bad, pr10HappyRemainder, pr10IccExp,
                        PR10_SAD, PR10_APP_PAN_STR));
        assertTrue(ex.getMessage().toLowerCase().contains("hash"),
                "expected 'hash' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverICCPublicKey_BadPadding_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] shortIccModulus = java.util.Arrays.copyOf(pr10IccModulus, 48);
        byte[] payload = buildICCPayload(PR10_APP_PAN_BCD, PR9_EXP_FUTURE, PR9_SERIAL,
                (byte) 0x01, (byte) 0x01, shortIccModulus, pr10IccExp,
                PR10_SAD, (byte) 0xBC);
        byte[] badPaddingCert = signWithIssuer(payload);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverICCPublicKey(issuer, badPaddingCert, null,
                        pr10IccExp, PR10_SAD, PR10_APP_PAN_STR));
        assertTrue(ex.getMessage().toLowerCase().contains("pad pattern"),
                "expected 'pad pattern' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverICCPublicKey_SADCorruption_Throws() throws Throwable {
        // Pass a different SAD at recovery time than was used at cert build
        // time. The cert is otherwise valid; only the SAD-in-hash-input
        // changes. This is unique to ICC PK recovery (vs Issuer PK).
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] wrongSad = ISOUtil.hex2byte("DEADBEEFCAFEBABE");
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverICCPublicKey(issuer, pr10HappyCert, pr10HappyRemainder,
                        pr10IccExp, wrongSad, PR10_APP_PAN_STR));
        assertTrue(ex.getMessage().toLowerCase().contains("hash"),
                "expected 'hash' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverICCPublicKey_UnsupportedHashAlgo_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] bad = mutateAndSignICC(pr10HappyCert, p -> p[17] = (byte) 0x02);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverICCPublicKey(issuer, bad, pr10HappyRemainder, pr10IccExp,
                        PR10_SAD, PR10_APP_PAN_STR));
        assertTrue(ex.getMessage().toLowerCase().contains("hash algorithm"),
                "expected 'hash algorithm' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverICCPublicKey_ExpiredDate_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] payload = buildICCPayload(PR10_APP_PAN_BCD, PR9_EXP_PAST, PR9_SERIAL,
                (byte) 0x01, (byte) 0x01, pr10IccModulus, pr10IccExp, PR10_SAD);
        byte[] expiredCert = signWithIssuer(payload);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverICCPublicKey(issuer, expiredCert, pr10HappyRemainder,
                        pr10IccExp, PR10_SAD, PR10_APP_PAN_STR));
        assertTrue(ex.getMessage().toLowerCase().contains("expired"),
                "expected 'expired' in error: " + ex.getMessage());
    }

    @Test
    public void testRecoverICCPublicKey_PanMismatch_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.recoverICCPublicKey(issuer, pr10HappyCert, pr10HappyRemainder,
                        pr10IccExp, PR10_SAD, "99999999999999"));
        assertTrue(ex.getMessage().toLowerCase().contains("application pan"),
                "expected 'application pan' in error: " + ex.getMessage());
    }

    // ----------------------------------------------------------------------
    // PR 11 — Verify Signed Static Application Data (EMV 4.4 Book 2 §5.4)
    // ----------------------------------------------------------------------
    //
    // Reuses PR 9's CA + Issuer keypair fixture. Builds SSAD by signing
    // (format-prefix || hash-alg || DAC || pad-pattern || SAD)'s hash with
    // the issuer private exponent, then recovers via verifySDA.

    private static final byte[] PR11_DAC = ISOUtil.hex2byte("1234");
    private static byte[] pr11HappySSAD;

    @BeforeAll
    public static void setUpPR11Fixtures() throws Exception {
        // Build the canonical "happy" SSAD signed by the issuer. The issuer
        // keypair (pr10IssuerD, pr9IssuerN) was captured during the PR 9
        // fixture setup; PR 11 just consumes it.
        pr11HappySSAD = buildSSAD(PR11_DAC, (byte) 0x01, (byte) 0x03,
                (byte) 0xBB, PR10_SAD);
    }

    private static byte[] buildSSAD(byte[] dac, byte hashAlg, byte format,
            byte padByte, byte[] sad) throws Exception {
        int ni = PR9_NI;
        byte[] payload = new byte[ni];
        payload[0] = (byte) 0x6A;
        payload[1] = format;
        payload[2] = hashAlg;
        System.arraycopy(dac, 0, payload, 3, 2);
        // Pad pattern: bytes 5..ni-21 = padByte
        for (int i = 5; i < ni - 21; i++) payload[i] = padByte;
        // Hash over payload[1..ni-21) || sad
        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-1");
        sha.update(payload, 1, ni - 22);
        if (sad != null && sad.length > 0) sha.update(sad);
        System.arraycopy(sha.digest(), 0, payload, ni - 21, 20);
        payload[ni - 1] = (byte) 0xBC;
        return signWithIssuer(payload);
    }

    private static byte[] mutateAndSignSSAD(byte[] signedSSAD, java.util.function.Consumer<byte[]> mutator) {
        java.math.BigInteger sig = new java.math.BigInteger(1, signedSSAD);
        byte[] payload = bigIntToFixed(sig.modPow(pr10IssuerE, pr9IssuerN), signedSSAD.length);
        mutator.accept(payload);
        return signWithIssuer(payload);
    }

    @Test
    public void testVerifySDA_HappyPath() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);

        byte[] dac = jcesecmod.verifySDA(issuer, pr11HappySSAD, PR10_SAD);
        assertArrayEquals(PR11_DAC, dac);
        assertEquals(2, dac.length);
    }

    @Test
    public void testVerifySDA_BadHeader_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] bad = mutateAndSignSSAD(pr11HappySSAD, p -> p[0] = (byte) 0x6B);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifySDA(issuer, bad, PR10_SAD));
        assertTrue(ex.getMessage().toLowerCase().contains("header"),
                "expected 'header' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifySDA_BadFormat_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        // 0x03 → 0x02 (issuer cert format used by mistake)
        byte[] bad = mutateAndSignSSAD(pr11HappySSAD, p -> p[1] = (byte) 0x02);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifySDA(issuer, bad, PR10_SAD));
        assertTrue(ex.getMessage().toLowerCase().contains("signed data format"),
                "expected 'signed data format' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifySDA_BadTrailer_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] bad = mutateAndSignSSAD(pr11HappySSAD, p -> p[PR9_NI - 1] = (byte) 0xBD);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifySDA(issuer, bad, PR10_SAD));
        assertTrue(ex.getMessage().toLowerCase().contains("trailer"),
                "expected 'trailer' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifySDA_UnsupportedHashAlgo_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] bad = mutateAndSignSSAD(pr11HappySSAD, p -> p[2] = (byte) 0x02);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifySDA(issuer, bad, PR10_SAD));
        assertTrue(ex.getMessage().toLowerCase().contains("hash algorithm"),
                "expected 'hash algorithm' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifySDA_BadPadding_Throws() throws Throwable {
        // Build SSAD with pad byte 0xBC instead of 0xBB. Hash is consistent
        // with the cert (signed correctly); only the structural pad-pattern
        // check rejects.
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] badPadding = buildSSAD(PR11_DAC, (byte) 0x01, (byte) 0x03,
                (byte) 0xBC, PR10_SAD);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifySDA(issuer, badPadding, PR10_SAD));
        assertTrue(ex.getMessage().toLowerCase().contains("pad pattern"),
                "expected 'pad pattern' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifySDA_BadHash_Throws() throws Throwable {
        // Flip a bit in the embedded hash (bytes ni-21..ni-2).
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] bad = mutateAndSignSSAD(pr11HappySSAD, p -> p[PR9_NI - 10] ^= 0x01);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifySDA(issuer, bad, PR10_SAD));
        assertTrue(ex.getMessage().toLowerCase().contains("hash"),
                "expected 'hash' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifySDA_SADCorruption_Throws() throws Throwable {
        // Pass a different SAD at verify time than was used at signing.
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        byte[] wrongSad = ISOUtil.hex2byte("DEADBEEFCAFEBABE");
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifySDA(issuer, pr11HappySSAD, wrongSad));
        assertTrue(ex.getMessage().toLowerCase().contains("hash"),
                "expected 'hash' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifySDA_WrongLength_Throws() throws Throwable {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        // Truncate the SSAD by one byte; should fail the length check.
        byte[] tooShort = java.util.Arrays.copyOfRange(pr11HappySSAD, 0, pr11HappySSAD.length - 1);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifySDA(issuer, tooShort, PR10_SAD));
        assertTrue(ex.getMessage().toLowerCase().contains("length"),
                "expected 'length' in error: " + ex.getMessage());
    }

    // ----------------------------------------------------------------------
    // PR 12 — Verify Signed Dynamic Application Data (EMV 4.4 Book 2 §6.5)
    // ----------------------------------------------------------------------
    //
    // Chains PR 9 → PR 10 → PR 12: recover Issuer PK, recover ICC PK, sign
    // an SDAD with the ICC private key, recover via verifyDDA.

    private static final byte[] PR12_DDOL = ISOUtil.hex2byte("9F37049988776655");
    private static final byte[] PR12_ICC_DYNAMIC_NUMBER = ISOUtil.hex2byte("12345678");

    private static java.math.BigInteger pr12IccD;
    private static java.math.BigInteger pr12IccE;
    private static java.math.BigInteger pr12IccN;
    private static byte[] pr12HappySDAD;

    // Called from setUpPR10Fixtures (NOT a separate @BeforeAll method) to
    // guarantee setUpPR9Fixtures and setUpPR10Fixtures have run first;
    // JUnit 5 does not order multiple @BeforeAll methods deterministically.
    private static void setUpPR12Fixtures() throws Exception {
        // Builds the canonical "happy" SDAD signed with the ICC private key
        // (pr12IccD captured during setUpPR10Fixtures).
        pr12HappySDAD = buildSDAD(PR12_ICC_DYNAMIC_NUMBER, (byte) 0x01,
                (byte) 0x05, (byte) 0xBB, PR12_DDOL);

        // Continue into PR 13 setup while we hold all dependencies.
        setUpPR13Fixtures();
    }

    private static byte[] buildSDAD(byte[] iccDynamicNumber, byte hashAlg, byte format,
            byte padByte, byte[] ddol) throws Exception {
        int nic = pr10IccModulus.length;      // 64
        int ldn = iccDynamicNumber.length;
        int ldd = 1 + ldn;                    // LDN byte + dynamic number bytes
        byte[] payload = new byte[nic];
        payload[0] = (byte) 0x6A;
        payload[1] = format;
        payload[2] = hashAlg;
        payload[3] = (byte) ldd;
        payload[4] = (byte) ldn;
        System.arraycopy(iccDynamicNumber, 0, payload, 5, ldn);
        for (int i = 4 + ldd; i < nic - 21; i++) payload[i] = padByte;
        // Hash over payload[1..nic-21) || ddol
        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-1");
        sha.update(payload, 1, nic - 22);
        if (ddol != null && ddol.length > 0) sha.update(ddol);
        System.arraycopy(sha.digest(), 0, payload, nic - 21, 20);
        payload[nic - 1] = (byte) 0xBC;
        return signWithICC(payload);
    }

    private static byte[] signWithICC(byte[] payload) {
        java.math.BigInteger m = new java.math.BigInteger(1, payload);
        java.math.BigInteger s = m.modPow(pr12IccD, pr12IccN);
        return bigIntToFixed(s, payload.length);
    }

    private static byte[] mutateAndSignSDAD(byte[] signedSDAD, java.util.function.Consumer<byte[]> mutator) {
        java.math.BigInteger sig = new java.math.BigInteger(1, signedSDAD);
        byte[] payload = bigIntToFixed(sig.modPow(pr12IccE, pr12IccN), signedSDAD.length);
        mutator.accept(payload);
        return signWithICC(payload);
    }

    private static byte[] mutateRehashAndSignSDAD(byte[] signedSDAD,
            java.util.function.Consumer<byte[]> mutator, byte[] ddol) throws Exception {
        java.math.BigInteger sig = new java.math.BigInteger(1, signedSDAD);
        byte[] payload = bigIntToFixed(sig.modPow(pr12IccE, pr12IccN), signedSDAD.length);
        mutator.accept(payload);
        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-1");
        sha.update(payload, 1, payload.length - 22);
        if (ddol != null && ddol.length > 0) sha.update(ddol);
        System.arraycopy(sha.digest(), 0, payload, payload.length - 21, 20);
        return signWithICC(payload);
    }

    private static EMVICCPublicKey recoverICCForPR12() throws Exception {
        EMVIssuerPublicKey issuer = jcesecmod.recoverIssuerPublicKey(
                pr9CaPublicKey, pr9HappyCert, pr9HappyRemainder, pr9IssuerExp, PR9_PAN);
        return jcesecmod.recoverICCPublicKey(issuer, pr10HappyCert, pr10HappyRemainder,
                pr10IccExp, PR10_SAD, PR10_APP_PAN_STR);
    }

    @Test
    public void testVerifyDDA_HappyPath() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] dyn = jcesecmod.verifyDDA(icc, pr12HappySDAD, PR12_DDOL);
        assertArrayEquals(PR12_ICC_DYNAMIC_NUMBER, dyn);
        assertEquals(4, dyn.length);
    }

    @Test
    public void testVerifyDDA_BadHeader_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] bad = mutateAndSignSDAD(pr12HappySDAD, p -> p[0] = (byte) 0x6B);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyDDA(icc, bad, PR12_DDOL));
        assertTrue(ex.getMessage().toLowerCase().contains("header"),
                "expected 'header' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyDDA_BadFormat_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        // 0x05 → 0x03 (SSAD format used by mistake)
        byte[] bad = mutateAndSignSDAD(pr12HappySDAD, p -> p[1] = (byte) 0x03);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyDDA(icc, bad, PR12_DDOL));
        assertTrue(ex.getMessage().toLowerCase().contains("signed data format"),
                "expected 'signed data format' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyDDA_BadTrailer_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] bad = mutateAndSignSDAD(pr12HappySDAD,
                p -> p[pr10IccModulus.length - 1] = (byte) 0xBD);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyDDA(icc, bad, PR12_DDOL));
        assertTrue(ex.getMessage().toLowerCase().contains("trailer"),
                "expected 'trailer' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyDDA_UnsupportedHashAlgo_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] bad = mutateAndSignSDAD(pr12HappySDAD, p -> p[2] = (byte) 0x02);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyDDA(icc, bad, PR12_DDOL));
        assertTrue(ex.getMessage().toLowerCase().contains("hash algorithm"),
                "expected 'hash algorithm' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyDDA_BadPadding_Throws() throws Throwable {
        // Build SDAD with pad byte 0xBC instead of 0xBB. Hash signed
        // consistently with the corrupt pad — structural check rejects.
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] badPadding = buildSDAD(PR12_ICC_DYNAMIC_NUMBER, (byte) 0x01,
                (byte) 0x05, (byte) 0xBC, PR12_DDOL);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyDDA(icc, badPadding, PR12_DDOL));
        assertTrue(ex.getMessage().toLowerCase().contains("pad pattern"),
                "expected 'pad pattern' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyDDA_BadDynamicDataLength_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] bad = mutateRehashAndSignSDAD(pr12HappySDAD,
                p -> p[3] = (byte) ((p[4] & 0xff) + 2), PR12_DDOL);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyDDA(icc, bad, PR12_DDOL));
        assertTrue(ex.getMessage().toLowerCase().contains("dynamic data length"),
                "expected 'dynamic data length' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyDDA_BadHash_Throws() throws Throwable {
        // Flip a bit in the embedded hash (bytes nic-21..nic-2).
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] bad = mutateAndSignSDAD(pr12HappySDAD,
                p -> p[pr10IccModulus.length - 10] ^= 0x01);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyDDA(icc, bad, PR12_DDOL));
        assertTrue(ex.getMessage().toLowerCase().contains("hash"),
                "expected 'hash' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyDDA_DDOLCorruption_Throws() throws Throwable {
        // Pass a different DDOL at verify than was used at signing.
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] wrongDDOL = ISOUtil.hex2byte("DEADBEEFCAFEBABE");
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyDDA(icc, pr12HappySDAD, wrongDDOL));
        assertTrue(ex.getMessage().toLowerCase().contains("hash"),
                "expected 'hash' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyDDA_WrongLength_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] tooShort = java.util.Arrays.copyOfRange(pr12HappySDAD, 0, pr12HappySDAD.length - 1);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyDDA(icc, tooShort, PR12_DDOL));
        assertTrue(ex.getMessage().toLowerCase().contains("length"),
                "expected 'length' in error: " + ex.getMessage());
    }

    // ----------------------------------------------------------------------
    // PR 13 — Verify CDA (Combined DDA + AC, EMV 4.4 Book 2 §6.6)
    // ----------------------------------------------------------------------
    //
    // CDA SDAD shares EMV tag 0x9F4B with DDA SDAD (PR 12) but the inner
    // ICC Dynamic Data block carries LDN + ICC Dynamic Number + CID + AC +
    // SHA-1(transactionData), giving LDD = LDN + 30. The signature input
    // is recovered[1..nic-21) || UN (the terminal's Unpredictable Number).

    private static final byte[] PR13_UN  = ISOUtil.hex2byte("9988AABB");
    private static final byte[] PR13_AC  = ISOUtil.hex2byte("ABCDEF0123456789");
    private static final byte   PR13_CID = (byte) 0x40;
    private static final byte[] PR13_TRANSACTION_DATA = ISOUtil.hex2byte(
            "9F02060000000010009F0306000000000000");
    private static final byte[] PR13_ICC_DYNAMIC_NUMBER = ISOUtil.hex2byte("DEADBEEF");

    private static byte[] pr13HappyCDASDAD;

    // Called from setUpPR12Fixtures (NOT a separate @BeforeAll method) for
    // the same reason as setUpPR10/12: deterministic ordering of fixtures
    // with cross-dependencies.
    private static void setUpPR13Fixtures() throws Exception {
        pr13HappyCDASDAD = buildCDASDAD(PR13_ICC_DYNAMIC_NUMBER, PR13_CID,
                PR13_AC, PR13_TRANSACTION_DATA, (byte) 0xBB, (byte) 0x01, (byte) 0x05);
    }

    private static byte[] buildCDASDAD(byte[] iccDynamicNumber, byte cid,
            byte[] ac, byte[] transactionData, byte padByte,
            byte hashAlg, byte format) throws Exception {
        int nic = pr10IccModulus.length;          // 64
        int ldn = iccDynamicNumber.length;        // 4
        int ldd = ldn + 30;                       // 34 for LDN=4
        byte[] payload = new byte[nic];
        payload[0] = (byte) 0x6A;
        payload[1] = format;
        payload[2] = hashAlg;
        payload[3] = (byte) ldd;
        payload[4] = (byte) ldn;
        System.arraycopy(iccDynamicNumber, 0, payload, 5, ldn);
        payload[5 + ldn] = cid;
        System.arraycopy(ac, 0, payload, 5 + ldn + 1, 8);
        // Transaction Data Hash
        java.security.MessageDigest sha = java.security.MessageDigest.getInstance("SHA-1");
        byte[] txnHash = sha.digest(transactionData == null ? new byte[0] : transactionData);
        System.arraycopy(txnHash, 0, payload, 5 + ldn + 9, 20);
        for (int i = 4 + ldd; i < nic - 21; i++) payload[i] = padByte;
        // Outer hash: payload[1..nic-21) || UN
        sha.reset();
        sha.update(payload, 1, nic - 22);
        sha.update(PR13_UN);
        System.arraycopy(sha.digest(), 0, payload, nic - 21, 20);
        payload[nic - 1] = (byte) 0xBC;
        return signWithICC(payload);
    }

    private static byte[] mutateAndSignCDASDAD(byte[] signed, java.util.function.Consumer<byte[]> mutator) {
        java.math.BigInteger sig = new java.math.BigInteger(1, signed);
        byte[] payload = bigIntToFixed(sig.modPow(pr12IccE, pr12IccN), signed.length);
        mutator.accept(payload);
        return signWithICC(payload);
    }

    @Test
    public void testVerifyCDA_HappyPath() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        EMVCDAResult result = jcesecmod.verifyCDA(icc, pr13HappyCDASDAD,
                PR13_UN, PR13_AC, PR13_TRANSACTION_DATA);
        assertArrayEquals(PR13_ICC_DYNAMIC_NUMBER, result.iccDynamicNumber());
        assertEquals(PR13_CID, result.cid());
    }

    @Test
    public void testVerifyCDA_BadHeader_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] bad = mutateAndSignCDASDAD(pr13HappyCDASDAD, p -> p[0] = (byte) 0x6B);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyCDA(icc, bad, PR13_UN, PR13_AC, PR13_TRANSACTION_DATA));
        assertTrue(ex.getMessage().toLowerCase().contains("header"),
                "expected 'header' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyCDA_BadFormat_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] bad = mutateAndSignCDASDAD(pr13HappyCDASDAD, p -> p[1] = (byte) 0x03);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyCDA(icc, bad, PR13_UN, PR13_AC, PR13_TRANSACTION_DATA));
        assertTrue(ex.getMessage().toLowerCase().contains("signed data format"),
                "expected 'signed data format' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyCDA_BadTrailer_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] bad = mutateAndSignCDASDAD(pr13HappyCDASDAD,
                p -> p[pr10IccModulus.length - 1] = (byte) 0xBD);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyCDA(icc, bad, PR13_UN, PR13_AC, PR13_TRANSACTION_DATA));
        assertTrue(ex.getMessage().toLowerCase().contains("trailer"),
                "expected 'trailer' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyCDA_UnsupportedHashAlgo_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] bad = mutateAndSignCDASDAD(pr13HappyCDASDAD, p -> p[2] = (byte) 0x02);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyCDA(icc, bad, PR13_UN, PR13_AC, PR13_TRANSACTION_DATA));
        assertTrue(ex.getMessage().toLowerCase().contains("hash algorithm"),
                "expected 'hash algorithm' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyCDA_BadPadding_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] badPad = buildCDASDAD(PR13_ICC_DYNAMIC_NUMBER, PR13_CID,
                PR13_AC, PR13_TRANSACTION_DATA, (byte) 0xBC, (byte) 0x01, (byte) 0x05);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyCDA(icc, badPad, PR13_UN, PR13_AC, PR13_TRANSACTION_DATA));
        assertTrue(ex.getMessage().toLowerCase().contains("pad pattern"),
                "expected 'pad pattern' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyCDA_BadHash_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] bad = mutateAndSignCDASDAD(pr13HappyCDASDAD,
                p -> p[pr10IccModulus.length - 10] ^= 0x01);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyCDA(icc, bad, PR13_UN, PR13_AC, PR13_TRANSACTION_DATA));
        assertTrue(ex.getMessage().toLowerCase().contains("hash"),
                "expected 'hash' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyCDA_ACMismatch_Throws() throws Throwable {
        // Unique to CDA — the AC embedded in the SDAD does not match the
        // supplied AC. This catches a malicious card that signs one AC
        // and returns a different one out-of-band.
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] differentAC = ISOUtil.hex2byte("FFEEDDCCBBAA9988");
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyCDA(icc, pr13HappyCDASDAD, PR13_UN,
                        differentAC, PR13_TRANSACTION_DATA));
        assertTrue(ex.getMessage().toLowerCase().contains("application cryptogram"),
                "expected 'application cryptogram' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyCDA_TransactionDataMismatch_Throws() throws Throwable {
        // Unique to CDA — the transaction data hash embedded in the SDAD
        // does not match SHA-1 of supplied transaction data.
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] differentTxn = ISOUtil.hex2byte("9F0206000000099999");
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyCDA(icc, pr13HappyCDASDAD, PR13_UN, PR13_AC, differentTxn));
        assertTrue(ex.getMessage().toLowerCase().contains("transaction data hash"),
                "expected 'transaction data hash' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyCDA_UNCorruption_Throws() throws Throwable {
        // UN is in the outer hash input; mismatching it surfaces as a
        // hash failure (analogous to PR 12's DDOLCorruption case).
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] wrongUN = ISOUtil.hex2byte("00000000");
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyCDA(icc, pr13HappyCDASDAD, wrongUN, PR13_AC, PR13_TRANSACTION_DATA));
        assertTrue(ex.getMessage().toLowerCase().contains("hash"),
                "expected 'hash' in error: " + ex.getMessage());
    }

    @Test
    public void testVerifyCDA_WrongLength_Throws() throws Throwable {
        EMVICCPublicKey icc = recoverICCForPR12();
        byte[] tooShort = java.util.Arrays.copyOfRange(pr13HappyCDASDAD, 0, pr13HappyCDASDAD.length - 1);
        SMException ex = assertThrows(SMException.class, () ->
                jcesecmod.verifyCDA(icc, tooShort, PR13_UN, PR13_AC, PR13_TRANSACTION_DATA));
        assertTrue(ex.getMessage().toLowerCase().contains("length"),
                "expected 'length' in error: " + ex.getMessage());
    }

}
