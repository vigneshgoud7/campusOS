package org.campusos.application;

import jakarta.servlet.http.HttpSession;
import java.util.UUID;
import java.util.function.Function;
import org.campusos.identity.InstitutionAccess;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;

@org.springframework.stereotype.Component
record TenantCommand(TransactionTemplate transactions, InstitutionAccess identity) {
    <T> T run(OidcUser user, HttpSession session, UUID tenant, Function<UUID, T> operation) {
        synchronized (WebUtils.getSessionMutex(session)) {
            if (!tenant.equals(session.getAttribute("activeInstitution")))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Institution selection changed");
            return transactions.execute(tx -> operation.apply(identity.bind(user.getIssuer().toString(), user.getSubject(), tenant)));
        }
    }

}
