# ADR003: separate library and executable artifacts

The first full `mvn -Ppayment-lifecycle verify` exposed an existing packaging bug:
Spring Boot repackage replaced each service's main artifact with BOOT-INF layout,
so the later lifecycle test module could not compile imports of service classes.

Keep the ordinary JAR as the main artifact; attach runnable Spring Boot JARs with
classifier exec on all service modules. Dockerfiles now copy *-exec.jar. This changes
no existing image/container, API or dependency version. It enables actual verify
(not just test) for the existing composition profile and preserves independent
runnable services. Validate both reactor profile and image builds after the change.
