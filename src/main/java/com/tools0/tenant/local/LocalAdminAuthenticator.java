package com.tools0.tenant.local;

import com.tools0.config.Tools0Properties;
import com.tools0.web.admin.AdminAuthenticator;
import com.tools0.web.admin.AdminGuard;
import com.tools0.web.admin.AdminPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * The pilot sign-in: with TOOLS0_ADMIN_PASSWORD set, anyone who signs in over HTTP Basic as user "admin"; without
 * it, only requests made directly from this machine. Either way the principal administers the configured tenant.
 */
@Component
public class LocalAdminAuthenticator implements AdminAuthenticator {

    private static final String USER = "admin";

    private final Tools0Properties props;
    private final LocalTenantResolver local;

    public LocalAdminAuthenticator(Tools0Properties props, LocalTenantResolver local) {
        this.props = props;
        this.local = local;
    }

    @Override
    public Optional<AdminPrincipal> authenticate(HttpServletRequest request) {
        boolean allowed = props.adminPasswordSet()
                ? passwordMatches(request.getHeader("Authorization"))
                : fromThisMachine(request);
        if (!allowed) {
            return Optional.empty();
        }
        var tenant = local.tenant();
        return Optional.of(new AdminPrincipal(tenant.id(), USER));
    }

    @Override
    public void deny(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (props.adminPasswordSet()) {
            response.setHeader("WWW-Authenticate", "Basic realm=\"tools0 admin\", charset=\"UTF-8\"");
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
        } else {
            response.sendError(HttpServletResponse.SC_FORBIDDEN,
                    "Admin pages are only available on the machine tools0 runs on until TOOLS0_ADMIN_PASSWORD is set.");
        }
    }

    private boolean passwordMatches(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            return false;
        }
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(authorization.substring(6).trim()),
                    StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return false;
        }
        int colon = decoded.indexOf(':');
        if (colon < 0) {
            return false;
        }
        // Both comparisons always run, so a wrong user name takes as long as a wrong password.
        boolean userOk = AdminGuard.sameValue(decoded.substring(0, colon), USER);
        boolean passwordOk = AdminGuard.sameValue(decoded.substring(colon + 1), props.adminPassword());
        return userOk & passwordOk;
    }

    /** True for localhost, 127.0.0.1 and [::1], with or without a port. Without a Host header the server name decides. */
    static boolean loopbackHost(String hostHeader, String serverName) {
        String host = hostHeader == null ? serverName : hostHeader.strip();
        if (host == null) {
            return false;
        }
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            host = end < 0 ? host : host.substring(0, end + 1);
        } else {
            int colon = host.indexOf(':');
            host = colon < 0 ? host : host.substring(0, colon);
        }
        host = host.toLowerCase(java.util.Locale.ROOT);
        return host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]");
    }

    /**
     * True for a loopback connection that did not come through a proxy. A reverse proxy on
     * this machine makes every visitor look local, so anything carrying forwarding headers
     * is refused, and so is any Host other than localhost, 127.0.0.1 or [::1]: set TOOLS0_ADMIN_PASSWORD when tools0
     * sits behind a proxy or is reached by another name.
     */
    private static boolean fromThisMachine(HttpServletRequest request) {
        if (request.getHeader("X-Forwarded-For") != null || request.getHeader("Forwarded") != null) {
            return false;
        }
        // A page served under another name (DNS rebinding, a forged Host) is not "this machine".
        if (!loopbackHost(request.getHeader("Host"), request.getServerName())) {
            return false;
        }
        try {
            // The remote address is an IP literal, so this does no DNS lookup.
            return InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress();
        } catch (UnknownHostException | RuntimeException e) {
            return false;
        }
    }
}
