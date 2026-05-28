# Publishing Spring Modulith docs to Confluence

The repository has a dedicated Gradle task for generating Spring Modulith documentation:

```bash
./gradlew generateModulithDocs
```

It writes AsciiDoc and PlantUML files to:

```text
build/spring-modulith-docs/
```

The CI publishing script is:

```bash
scripts/publish-modulith-docs-to-confluence.sh
```

## CI dependencies

The CI runner must have:

- `curl`
- `jq`
- `asciidoctor`
- the `asciidoctor-diagram` gem
- the `asciidoctor-diagram-plantuml` gem

Example install step:

```bash
gem install asciidoctor asciidoctor-diagram asciidoctor-diagram-plantuml
```

## Required environment variables

```bash
CONFLUENCE_BASE_URL=https://your-domain.atlassian.net/wiki
CONFLUENCE_EMAIL=developer@example.com
CONFLUENCE_API_TOKEN=your-atlassian-api-token
CONFLUENCE_SPACE_KEY=ARCH
```

## Optional environment variables

```bash
CONFLUENCE_PAGE_ID=123456789
CONFLUENCE_PAGE_TITLE="Modulith Architecture"
CONFLUENCE_PARENT_PAGE_ID=987654321
MODULITH_SKIP_GENERATION=true
MODULITH_DOCS_DIR=build/spring-modulith-docs
MODULITH_RENDER_DIR=build/modulith-docs-rendered
```

If `CONFLUENCE_PAGE_ID` is omitted, the script looks for a page by `CONFLUENCE_PAGE_TITLE` in `CONFLUENCE_SPACE_KEY`. If it does not exist, the script creates it.

## What gets published

The script:

1. runs `./gradlew generateModulithDocs`;
2. renders `all-docs.adoc` to `modulith-docs.html`;
3. uploads the rendered HTML, generated AsciiDoc, PlantUML sources, and SVG/PNG diagrams as Confluence attachments;
4. inserts the rendered Modulith documentation into the Confluence page body;
5. keeps `modulith-docs.html` as a downloadable artifact, not as the primary way to read the docs.
