package com.ytdl.net;

import org.junit.Test;

import java.net.InetSocketAddress;
import java.net.Proxy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ProxyConfigTest {

    @Test
    public void testParseHttpAndBareHostPort() {
        ProxyConfig cfg1 = ProxyConfig.parseProxySpec("http://127.0.0.1:7897", "test");
        assertEquals(Proxy.Type.HTTP, cfg1.getProxy().type());
        InetSocketAddress addr1 = (InetSocketAddress) cfg1.getProxy().address();
        assertEquals("127.0.0.1", addr1.getHostString());
        assertEquals(7897, addr1.getPort());

        ProxyConfig cfg2 = ProxyConfig.parseProxySpec("127.0.0.1:10809", "test");
        assertEquals(Proxy.Type.HTTP, cfg2.getProxy().type());
        InetSocketAddress addr2 = (InetSocketAddress) cfg2.getProxy().address();
        assertEquals(10809, addr2.getPort());
    }

    @Test
    public void testParseSocks5AndWindowsPerProtocol() {
        ProxyConfig socks = ProxyConfig.parseProxySpec("socks5://127.0.0.1:7898", "test");
        assertEquals(Proxy.Type.SOCKS, socks.getProxy().type());

        ProxyConfig win = ProxyConfig.parseProxySpec("http=127.0.0.1:8080;https=127.0.0.1:8443", "win");
        assertEquals(Proxy.Type.HTTP, win.getProxy().type());
        InetSocketAddress addr = (InetSocketAddress) win.getProxy().address();
        assertEquals(8443, addr.getPort());
    }

    @Test
    public void testAuthenticatedProxyAndNoProxy() {
        ProxyConfig auth = ProxyConfig.parseProxySpec("http://alice:secret@127.0.0.1:8888", "test");
        assertNotNull(auth.getProxyAuthorizationHeader());
        assertTrue(auth.getProxyAuthorizationHeader().startsWith("Basic "));

        ProxyConfig direct = ProxyConfig.resolve("http://127.0.0.1:7897", true);
        assertTrue(direct.isDirect());
    }

    @Test(expected = IllegalArgumentException.class)
    public void testRejectInvalidProxy() {
        ProxyConfig.parseProxySpec("http://127.0.0.1", "test");
    }
}
