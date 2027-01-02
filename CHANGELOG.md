<!-- Keep a Changelog guide -> https://keepachangelog.com -->

# IntelliLucee Changelog

## Unreleased

### Fixed

- Replaced the deprecated file-specific daemon restart call used to refresh profiling inlays.
- Removed support for Lucee 6.2.x., since it is no longer supported.
- Updated formatter options to include new items provided by CLIF.

### Added

- Added on-demand Lucee DAP profiling for the active document, with inclusive execution-span timing and execution-count inlays. Variable memory usage is not provided by the profiling protocol.

## 9.6.1 - 2026-12-13

### Added

- Automatically register the Lucee-Services and Lucee-Project MCP servers with JetBrains Air.

### Changed

- Fixed a startup race condition that could leave the CFML language server executable in use while another launch refreshed it.
- Fixed false unclosed-tag errors after apostrophes in CFML template text.
- Fixed syntax highlighting of apostrophes in CFML template text.
- Fixed issue where certain functions were not showing in the code completion list due to case sensitivity.

## 0.9.5 - 2026-11-15

### Added

- Added support for creating ORM and REST components via File Actions.
- Added "Add REST Endpoint" action in the editor context menu to stub out REST endpoints.

## 0.9.4 - 2026-11-12

### Added

- Added documentation browser to the plugin.  Included copy of cfdocs documentation to allow user to browse and search docs.

### Changed

- Fixed icons on create CFML page menu to correctly represent the extension.
- Updated the support for exposing the MCP server within the project. Adds entry into the .junie/mcp/mcp.json file to expose the MCP server.

## 0.9.2 - 2026-11-07

### Added

- Added option to expose your codebase via an MCP server to help with AI plugins and applications (experimental).  Feature is turned off by default.

### Changed

- Updated the lexer to fix a possible bug with project scanning, causing an unresponsive IDE for very large projects.
- Replaced deprecated editor opening calls in `CFMLStructurePsiElement` with supported `OpenFileDescriptor.navigate` API.
- Updating the Structure View to collapse variables below function calls.

## 0.9.0

### Changed

- The CFML language server is now clif (formerly cfmleditor-lsp), downloaded from `cfmleditor/clif`. The `clif` archive is tried first and the `cfmleditor-lsp` one after it, so a pinned release from before the rename still installs, and an executable already downloaded under either name is still used.
- Structure View now is implemented similar to Java/JavaScript for CFC/CFS pages.
- Fixed project creating wizard to have code for the proxy, and cleaned up code generation for the CFML side.
- Debugger panel UI displayed to the user in the IDE immediately upon connecting to the DAP server.
- Path mapping datagrid table in DAP server profile settings supporting multiple path mappings and local directory selection via folder chooser.
- Remote DAP debugger maintains active socket connection and session lifecycle via process handler instead of immediately disconnecting.
- Remote DAP debugger configuration connects to the DAP server and sends DAP `attach` request with configured secret options.
- Line breakpoints now match default breakpoint variants, preventing inline breakpoint indicators from being displayed in the code editor and eliminating the source variant mismatch error.
- Line breakpoint indicators are now displayed only in the gutter rather than highlighting the line within the editor.
- Fixed support for line breakpoints via `setBreakpoints` DAP requests when connecting to the DAP server.
- Fixed support of comment tags (`<!--- ... --->`) in the commenter and editor. Added tests for commenter.

### Added

- Path mapping configuration (IDE prefix and server prefix) in DAP server settings, transmitted via `pathTransforms` in DAP `attach` requests.
- Structure view support for .CFM and CFML files including HTML tags parsing and hierarchy
- Generated `.gitignore` for new projects using the project generator.  Won't commit secret or IDE properties.
- Generated `README.md` file when using the project generator with directory structure and setup todos
- Generated sample `index.cfm` entry point with server info output when using the project generator
- Generated `Application.cfc` template with application name, timeouts, and datasource configuration when using the project generator
- Generated database secrets file (`db/secrets.txt`) for Postgres and Microsoft SQL Server when using the project generator
- Generated default datasource configuration in `Application.cfc` for Postgres and MSSQL databases when using the project generator
