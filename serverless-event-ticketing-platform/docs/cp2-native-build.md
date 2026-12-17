# CP2a — Local native executable proof

Additive patch to CP1 commit 7660412. No Java/POM/Terraform replacements. No AWS provisioning.

The existing Spring Boot Maven parent and native plugin supply the native profile. The builder uses the already verified GraalVM CE Java 21 image for this local proof. Its observed 21.0.2 version is old and must be reviewed before production deployment. Maven is copied from a Maven distribution container; compilation uses the GraalVM JDK, not Temurin.

From EventHub root in Windows PowerShell:

```powershell
$linuxProject = (wsl -d podman-machine-default -u root -- wslpath -a "$($PWD.Path)").Trim()
wsl -d podman-machine-default -u root -- podman build --platform linux/amd64 -f "$linuxProject/backend/Containerfile.native" -t localhost/eventhub-native:cp2 "$linuxProject/backend"
```

If wslpath does not work, use the known `/mnt/c/Users/.../serverless-event-ticketing-platform` WSL path.

Run the application in the foreground, publishing only to WSL loopback:

```powershell
wsl -d podman-machine-default -u root -- podman run --rm --name eventhub-native-cp2 -p 127.0.0.1:18080:8080 localhost/eventhub-native:cp2
```

Use a second PowerShell terminal to test from the Podman WSL machine:

```powershell
wsl -d podman-machine-default -u root -- curl -fsS http://127.0.0.1:18080/health
```

Expected JSON contains status=UP and service=eventhub. Stop with Ctrl+C or `wsl -d podman-machine-default -u root -- podman stop eventhub-native-cp2`.

The container runs a native executable on Amazon Linux 2023, without a JVM. It is a local proof, not yet a Lambda-ready image. Next add the AWS Lambda Web Adapter and review deployment/Terraform and costs. No ECR push or Terraform apply in CP2a.

References: https://docs.spring.io/spring-boot/3.5/how-to/native-image/developing-your-first-application.html and https://github.com/aws/aws-lambda-web-adapter.

The patch is statically reviewed; native compilation must be validated on the user's Podman environment.
