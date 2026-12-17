' Roku Terminal - unit tests for components/common/Util.brs (run with brs-cli)
' SPDX-License-Identifier: GPL-3.0-or-later
' Expected values were computed independently in Python (hmac/hashlib).
sub Main()
    m.fails = 0
    eq("hex2", hex2(171), "AB")
    eq("rgbStr", rgbStr(255, 0, 16), "0xFF0010FF")
    eq("normPw", normPw("abcd-2345 efgh-6789"), "ABCD2345EFGH6789")
    eq("hmac pair proof", hmacHex(normPw("ABCD-2345-EFGH-6789"), "pair|00ff|dev-1"), "662c7eda97f5fbda248fa882e53e51e783728093120ee81cd24a20949b635659")
    pem = "-----BEGIN CERTIFICATE-----" + Chr(10) + "MIIC/jCCAeagAwIBAgIJAN4kLVV01X5mMA0GCSqGSIb3DQEBDAUAMB4xHDAaBgNV" + Chr(10) + "BAMTE1Jva3UgVGVybWluYWwgQ0Egdm0wHhcNMjYxMjE0MTg1NDQ0WhcNNDYxMjA5" + Chr(10) + "MTg1NDQ0WjAeMRwwGgYDVQQDExNSb2t1IFRlcm1pbmFsIENBIHZtMIIBIjANBgkq" + Chr(10) + "hkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA5O/6hL6wvnnc7d4vJK+gFgsJR1JVEXMb" + Chr(10) + "rEKeQvGClOIjwkIHJ8Mykyev018QT9vjVzGyboL+5aOqCK4PbLkeusgXRT2DW/U+" + Chr(10) + "KbejoLBrPRzB2suRBtuPVjbAj6KkM7QNqMcsCRnpPD9qvbd5qYYhz4XlXX80og5H" + Chr(10) + "CRP4Z3XsED/54EWfOziY8PHgD2l8nr7oGMMQEYfXOgE86Pzxns2VbSBWoakAE5Ri" + Chr(10) + "IzitqPxoXC87Cj1NJX5wHUecuWLayqBRRwBiGKMhzNV0a1w7PCTnxvF/232+yxJ0" + Chr(10) + "ChX5eSaPA8VMSrrE0/lWrdL/V1hsVGb4K3PX10BfGfv8vYDzCU1s2QIDAQABoz8w" + Chr(10) + "PTAdBgNVHQ4EFgQU9AHgaayBEUdnrVnrcMZuqoCCaTUwCwYDVR0PBAQDAgEGMA8G" + Chr(10) + "A1UdEwEB/wQFMAMBAf8wDQYJKoZIhvcNAQEMBQADggEBAFsq+lhhyQpzTUEeO+KZ" + Chr(10) + "wsZXaAz2+wvOSF6QtdMRcin3pFesXNuT395qrLsybkZZ0DyRp2n3Z+chXm+kNPbT" + Chr(10) + "lNgKlf5Y11M7L86CK09NqMar1BzGQ4btXnv3CflX6b0vpjcSQBYUoLwFFEL3bdjw" + Chr(10) + "vXahdCBfHV7hqTLsLNc0Zz7y4AnLp9pLVBh/XQ72gU2Ntmg66IvlUlOM20P7A1gD" + Chr(10) + "0Z7isve8NgSshiqGOe6p8J61ah4VGog3BkdFGq7tJjPnPiDonY4ehplw0EyP6wwT" + Chr(10) + "QedYAv5U1wSRxCm32Q7q60hFDYPns5x2Uhjz+N2KE1RpX5OHECWwPOKIkQKBzCTK" + Chr(10) + "BIw=" + Chr(10) + "-----END CERTIFICATE-----"
    eq("pem fingerprint", pemFingerprint(pem), "b12e3f32f4f776e1a1598ce7198e1a93f55a4d1de392a678d732f4872263e3a6")
    hp = parseHostPort("rt://example.org:5000/", 47622)
    eq("url host", hp.host, "example.org")
    eq("url port", intStr(hp.port), "5000")
    hp = parseHostPort("192.168.1.100", 47622)
    eq("plain host", hp.host, "192.168.1.100")
    eq("default port", intStr(hp.port), "47622")
    hp = parseHostPort("[fd00::5]:6000", 47622)
    eq("v6 host", hp.host, "fd00::5")
    eq("v6 port", intStr(hp.port), "6000")
    th = getTheme("phosphor")
    pal = buildPalette(th)
    eq("palette size", intStr(pal.Count()), "256")
    eq("palette cube 196", pal[196], "0xFF0000FF")
    eq("palette gray 244", pal[244], "0x808080FF")
    eq("color default fg", colorOf(-1, pal, th), th.fg)
    eq("color default bg", colorOf(-2, pal, th), th.bg)
    eq("truecolor", colorOf(&h1000000 + &h0AC81E, pal, th), "0x0AC81EFF")
    eq("keybinds", intStr(defaultKeybinds().Count()) , "30")
    eq("fmtTime unused", fmtTime(0), "Not Used")
    if m.fails = 0 then
        print "ALL TESTS PASSED"
    else
        print "FAILURES: "; m.fails
    end if
end sub

sub eq(name as string, got as dynamic, want as dynamic)
    if got = want then
        print "ok   "; name
    else
        print "FAIL "; name; "  got: "; got; "  want: "; want
        m.fails = m.fails + 1
    end if
end sub
