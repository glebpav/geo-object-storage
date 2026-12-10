package io.geostore.control.application.usecase.object;

import io.geostore.control.application.boundary.ObjectPublications;
import io.geostore.control.domain.model.FirstCopy;
import io.geostore.control.domain.model.WriteReceipt;
import org.springframework.stereotype.Service;

@Service
public class RegisterFirstCopyUseCase {
    private final ObjectPublications objectPublications;

    public RegisterFirstCopyUseCase(ObjectPublications objectPublications) {
        this.objectPublications = objectPublications;
    }

    public WriteReceipt execute(
            String region,
            FirstCopy firstCopy
    ) {
        return objectPublications.register(
                region,
                firstCopy
        );
    }
}
