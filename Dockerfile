# The route service: DECISIONS.md, entries 43 and 44. Needs target/pfx.jar and data/adelaide.graph.
FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS java

FROM java AS checked
WORKDIR /check
COPY release/SHA256SUMS data/adelaide.graph ./
RUN grep ' adelaide.graph$' SHA256SUMS > wanted && sha256sum -c wanted

FROM java
WORKDIR /app
COPY --chmod=444 target/pfx.jar ./
COPY --chmod=444 --from=checked /check/adelaide.graph ./
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/pfx.jar", "serve", "--graph", "/app/adelaide.graph", "--host", "0.0.0.0", "--threads", "1", "--queue", "16"]
CMD ["--public", "https://agrim1305.github.io"]
