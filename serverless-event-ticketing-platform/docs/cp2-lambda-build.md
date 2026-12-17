# CP2B local Lambda image preparation

This additive patch preserves Containerfile.native and application sources. It uses a candidate Oracle GraalVM Java 21 builder and Lambda Web Adapter 0.9.1. Verify image availability, actual JDK patch level, native compiler target and runtime compatibility before deployment. The Maven native.buildArgs property must be confirmed in the compiler output; if it is not honored, configure the plugin explicitly before proceeding. Do not use -march=native.

Local HTTP smoke testing verifies the application only, not Lambda invocation. No AWS resources are created by the build. Review image versions and security findings before ECR upload. No Terraform apply or ECR push is authorized by this patch.
