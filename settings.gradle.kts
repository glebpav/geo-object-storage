rootProject.name = "geo-object-storage"

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

include(":libraries:policy-engine")
include(
    ":apps:identity-service",
    ":apps:regional-storage-service",
    ":apps:storage-control-service",
    ":apps:storage-policy-service",
    ":libraries:storage-client-sdk"
)
