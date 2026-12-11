package io.geostore.region.application.usecase.read;

import io.geostore.region.application.boundary.*;
import io.geostore.region.domain.model.BrowserGrant;

import org.springframework.stereotype.Service;

@Service
public class OpenBrowserLinkUseCase {
    private final BrowserAccess browserAccess;
    private final BrowserAdmission browserAdmission;
    private final ReadCatalog readCatalog;
    private final ReadAuthority readAuthority;

    public OpenBrowserLinkUseCase(
        BrowserAccess browserAccess,
        BrowserAdmission browserAdmission,
        ReadCatalog readCatalog,
        ReadAuthority readAuthority
    ) {
        this.browserAccess = browserAccess;
        this.browserAdmission = browserAdmission;
        this.readCatalog = readCatalog;
        this.readAuthority = readAuthority;
    }

    public record Opened(ReadCatalog.Admission admission, java.util.UUID logicalReadId, String originRegion) {}

    public Opened execute(String ticket) {
        BrowserGrant grant = browserAccess.verify(ticket);
        if (!readCatalog.hasEntry(
            grant.bucketId(),
            grant.key()
        )) {
            readCatalog.refresh(readAuthority.resolve(
                grant.bucketId(),
                grant.key()
            ));
        }
        return new Opened(
                browserAdmission.admit(grant),
                grant.logicalReadId(),
                grant.originRegion()
        );
    }
}
