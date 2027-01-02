package com.quetwo.intellilucee.project;

import com.intellij.facet.ui.ValidationResult;
import com.intellij.ide.util.projectWizard.AbstractNewProjectStep;
import com.intellij.ide.util.projectWizard.CustomStepProjectGenerator;
import com.intellij.ide.util.projectWizard.ProjectSettingsStepBase;
import com.intellij.ide.util.projectWizard.SettingsStep;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.impl.welcomeScreen.AbstractActionWithPanel;
import com.intellij.platform.DirectoryProjectGenerator;
import com.intellij.platform.ProjectGeneratorPeer;
import com.quetwo.intellilucee.CFMLIcon;
import com.quetwo.intellilucee.utils.QuickRandom;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.io.IOException;

public final class CFMLProjectGenerator implements DirectoryProjectGenerator<CFMLProjectGenerator.Settings>, CustomStepProjectGenerator<CFMLProjectGenerator.Settings>
{
    @Override
    public @NotNull String getName()
    {
        return "ColdFusion application";
    }

    @Override
    public @Nullable Icon getLogo()
    {
        return CFMLIcon.FILE;
    }

    @Override
    public @NotNull ProjectGeneratorPeer<Settings> createPeer()
    {
        return new Peer();
    }

    @Override
    public void generateProject(@NotNull Project project, @NotNull VirtualFile baseDir, @NotNull Settings settings, @Nullable Module module)
    {
        WriteAction.run(() -> {
            try
            {
                VirtualFile cfml = VfsUtil.createDirectoryIfMissing(baseDir, "frontend");
                if (cfml == null)
                {
                    return;
                }

                VirtualFile webroot = VfsUtil.createDirectoryIfMissing(cfml, "webroot");
                if (webroot == null)
                {
                    return;
                }

                writeFile(webroot, "index.cfm", indexCfm(settings));
                writeFile(webroot, "Application.cfc", applicationCfc(settings));
                writeFile(baseDir, ".gitignore", gitignore(settings));
                writeFile(baseDir, "README.md", readme(settings));

                if (settings.dockerEnabled)
                {
                    writeFile(baseDir, "docker-compose.yml", dockerCompose(settings));
                    writeFile(cfml, "Dockerfile", dockerfile(settings));
                    writeFile(cfml, "secrets.txt", cfSecretsFile());

                    if (settings.includeDatabase)
                    {
                        VirtualFile db = VfsUtil.createDirectoryIfMissing(baseDir, "db");
                        VfsUtil.createDirectoryIfMissing(db, "sql");
                        if (db != null)
                        {
                            writeFile(db, "secrets.txt", dbSecretsFile(settings));
                        }
                    }

                    if (settings.includeReverseProxy)
                    {
                        VirtualFile proxy = VfsUtil.createDirectoryIfMissing(baseDir, "proxy");
                        if (proxy != null)
                        {
                            writeFile(proxy, "config.toml", proxyConfigToml());
                        }
                    }
                }
            }
            catch (IOException ignored)
            {
            }
        });
    }

    @Override
    public @NotNull ValidationResult validate(@NotNull String baseDirPath)
    {
        if (baseDirPath.isBlank())
        {
            return new ValidationResult("Project location is required");
        }
        return ValidationResult.OK;
    }

    @Override
    public @NotNull AbstractActionWithPanel createStep(@NotNull DirectoryProjectGenerator<Settings> projectGenerator,
                                                       @NotNull AbstractNewProjectStep.AbstractCallback<Settings> callback)
    {
        return new ProjectSettingsStepBase<>(projectGenerator, callback);
    }

    private static void writeFile(@NotNull VirtualFile directory, @NotNull String name, @NotNull String content) throws IOException
    {
        VirtualFile file = directory.findChild(name);
        if (file == null)
        {
            file = directory.createChildData(CFMLProjectGenerator.class, name);
        }
        VfsUtil.saveText(file, content);
    }

    private static @NotNull String indexCfm(@NotNull Settings settings)
    {
        if (settings.includeDatabase)
        {
            return """
                    <cfquery name="testDate">
                        SELECT now() as NowDate
                    </cfquery>
                    <!DOCTYPE html>
                    <html lang="en">
                    <head>
                        <meta charset="UTF-8">
                        <title>%s</title>
                    </head>
                    <body>
                        <cfoutput>
                            <h1>Welcome to %s</h1>
                            <p>Running on #server.coldfusion.productname# version #server.lucee.version#</p>
                            <p>The database is working, and the reported time is : #TimeFormat(testDate.NowDate,"long")#</p>
                        </cfoutput>
                    </body>
                    </html>
                    """.formatted(settings.appName, settings.appName);
        }
        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                    <meta charset="UTF-8">
                    <title>%s</title>
                </head>
                <body>
                    <cfoutput>
                        <h1>Welcome to %s</h1>
                        <p>Running on #server.coldfusion.productname# version #server.lucee.version#</p>
                    </cfoutput>
                </body>
                </html>
                """.formatted(settings.appName, settings.appName);
    }

    private static @NotNull String applicationCfc(@NotNull Settings settings)
    {
        StringBuilder builder = new StringBuilder();
        builder.append("component {\n");
        builder.append("    this.name = \"").append(settings.appName).append("\";\n");
        builder.append("    this.sessionManagement = true;\n");
        builder.append("    this.sessionTimeout = createTimeSpan(0, 0, 30, 0);\n");
        builder.append("    this.applicationTimeout = createTimeSpan(0, 12, 0, 0);\n");
        if (settings.includeDatabase)
        {
            switch (settings.databaseType)
            {
                case "MySQL": case "MariaDB": case "mysql": case "mariadb":
                    builder.append("    this.datasource = \n{\n    class: 'com.mysql.cj.jdbc.Driver'\n      , bundleName: 'com.mysql.cj'\n      , bundleVersion: '9.6.0'\n      , connectionString: 'jdbc:mysql://db:3306/' & server.system.environment.MYSQL_DATABASE & '?characterEncoding=UTF-8&serverTimezone=Etc/UTC&autoReconnect=true&maxReconnects=3&allowMultiQueries=true'\n      , username: server.system.environment.MYSQL_USER\n      , password: server.system.environment.MYSQL_PASSWORD\n      , connectionLimit:100 // default:-1\n      , alwaysSetTimeout:true // default: false\n      , validate:false // default: false}\n}\n");
                    break;
                case "Postgres": case "postgres": case "PostgreSQL": case "postgresql":
                    builder.append("    this.datasource = \n{\n    class: 'org.postgresql.Driver'\n      , bundleName: 'org.postgresql.jdbc'\n      , bundleVersion: '42.7.4'\n      , connectionString: 'jdbc:postgresql://db:5432/' & server.system.environment.POSTGRES_DB\n      , username: server.system.environment.POSTGRES_USER\n      , password: server.system.environment.POSTGRES_PASSWORD\n      , connectionLimit:100 // default:-1\n      , alwaysSetTimeout:true // default: false\n      , validate:false // default: false;\n}\n");
                    break;
                case "MSSQL": case "mssql":
                    builder.append("    this.datasource = \n{\n    class: 'com.microsoft.sqlserver.jdbc.SQLServerDriver'\n      , bundleName: 'com.microsoft.sqlserver.mssql-jdbc'\n      , bundleVersion: '12.8.1.jre11'\n      , connectionString: 'jdbc:sqlserver://db:1433;trustServerCertificate=true'\n      , username: 'sa'\n      , password: server.system.environment.MSSQL_SA_PASSWORD\n      , connectionLimit:100 // default:-1\n      , alwaysSetTimeout:true // default: false\n      , validate:false // default: false;\n}\n");
                    break;
            }
        }
        builder.append("}\n");
        return builder.toString();
    }

    private static @NotNull String readme(@NotNull Settings settings)
    {
        StringBuilder builder = new StringBuilder();
        builder.append("# ").append(settings.appName).append("\n\n");
        builder.append("This project was generated using the ColdFusion project generator. Below is an overview of the project structure and a list of TODO items to help you get started.\n\n");
        builder.append("## Directory Structure\n\n");
        builder.append("- `frontend/` - ColdFusion application home directory.\n");
        builder.append("  - `frontend/webroot/` - Directory where ColdFusion code is stored.\n");
        builder.append("    - `frontend/webroot/Application.cfc` - Sample Application configuration file.\n");
        builder.append("    - `frontend/webroot/index.cfm` - Sample ColdFusion entry point page.\n");

        if (settings.dockerEnabled)
        {
            builder.append("  - `docker-compose.yml` - Multi-container Docker configuration file.\n");
            builder.append("  - `frontend/Dockerfile` - Dockerfile for the ColdFusion frontend application container.\n");
            builder.append("  - `frontend/secrets.txt` - Environment and secret variables for the ColdFusion container.\n");

            if (settings.includeDatabase)
            {
                builder.append("- `db/` - Database container configurations.\n");
                builder.append("  - `db/secrets.txt` - Database secrets and configuration passwords.\n");
                builder.append("  - `db/sql/` - Contains any SQL scripts to run on database startup.\n");
            }

            if (settings.includeReverseProxy)
            {
                builder.append("- `proxy/` - Traefik reverse proxy configuration directory.\n");
                builder.append("  - `proxy/config.toml` - Traefik reverse proxy configuration file.\n");
            }
        }

        builder.append("\n## TODO\n\n");
        builder.append("- Modify the `Application.cfc` file in `frontend/webroot/Application.cfc` to match your application's needs.\n");

        if (settings.dockerEnabled)
        {
            builder.append("- Change the Lucee administrator password located in `frontend/secrets.txt`.\n");

            if (settings.includeDebuggerPlugin)
            {
                builder.append("- The default Debugger Extension secret is `secret`; change it in `frontend/Dockerfile`.\n");
            }

            if (settings.includeDatabase)
            {
                builder.append("- Change the default database passwords located in `db/secrets.txt`.\n");
            }

            if (settings.includeReverseProxy)
            {
                builder.append("- Modify `docker-compose.yml` to include a proper domain name for the reverse proxy.\n");
            }
        }

        return builder.toString();
    }

    private static @NotNull String gitignore(@NotNull Settings settings)
    {
        StringBuilder builder = new StringBuilder();
        builder.append(".idea/\n");
        builder.append("*.iml\n");
        if (settings.dockerEnabled)
        {
            builder.append("frontend/secrets.txt\n");
        }
        if (settings.includeDatabase)
        {
            builder.append("db/secrets.txt\n");
        }
        return builder.toString();
    }

    private static @NotNull String dockerfile(@NotNull Settings settings)
    {
        String luceeDockerVersionNumber = switch (settings.luceeVersion)
        {
            case "7.0.x" -> "7.0";
            case "7.1.x" -> "7.1";
            case "8.0.x" -> "8.0";
            default -> "LATEST";
        };

        StringBuilder builder = new StringBuilder();
        builder.append("FROM lucee/lucee:").append(luceeDockerVersionNumber).append("\n\n");
        builder.append("RUN rm -R /var/www\n\n");
        builder.append("WORKDIR /var/www\n\n");
        builder.append("ENV LUCEE_LOGGING_FORCE_APPENDER=console\n");
        builder.append("ENV LUCEE_LOGGING_FORCE_LEVEL=warning\n");
        if (settings.includeDebuggerPlugin)
        {
            builder.append("\nENV LUCEE_EXTENSIONS=\"org.lucee:debugger-extension\"\n");
            builder.append("ENV LUCEE_DAP_SECRET=secret\n");
            builder.append("ENV LUCEE_DAP_HOST=0.0.0.0\n");
        }
        builder.append("\nCOPY ./webroot/ /var/www\n\n");
        builder.append("RUN /usr/local/tomcat/bin/prewarm.sh\n\n");
        builder.append("EXPOSE 8888");
        return builder.toString();
    }

    private static @NotNull String dockerCompose(@NotNull Settings settings)
    {
        StringBuilder builder = new StringBuilder();
        builder.append("services:\n");
        builder.append("  frontend:\n");
        builder.append("    build:\n");
        builder.append("      context: frontend/\n");
        builder.append("    container_name: ").append(settings.appName).append("\n");
        builder.append("    volumes:\n");
        builder.append("      - ./frontend/webroot:/var/www\n");
        builder.append("    env_file:\n");
        builder.append("      - ./frontend/secrets.txt\n");
        if (settings.includeDatabase)
        {
            builder.append("      - ./db/secrets.txt\n");
        }
        if (!settings.includeReverseProxy || settings.includeDebuggerPlugin)
        {
            builder.append("    ports:\n");
            if (!settings.includeReverseProxy)
            {
                builder.append("      - \"8888:8888\"\n");
            }
            if (settings.includeDebuggerPlugin)
            {
                builder.append("      - \"10000:10000\"\n");
            }
        }
        if (settings.includeReverseProxy)
        {
            builder.append("    labels:\n");
            builder.append("      - \"traefik.enable=true\"\n");
            builder.append("      - \"traefik.http.routers.frontend.entrypoints=web\"\n");
            builder.append("      - \"traefik.http.routers.frontends.entrypoints=websecure\"\n");
            builder.append("      - \"traefik.http.routers.frontends.tls=true\"\n");
            builder.append("      - \"traefik.http.routers.frontends.tls.certresolver=myresolver\"\n");
            builder.append("      - \"traefik.http.services.web.loadbalancer.server.port=8888\"\n");
            builder.append("      - \"traefik.http.routers.frontends.tls.domains[0].main=").append(settings.domainName).append("\"\n");
        }

        if (settings.includeDatabase)
        {
            builder.append("\n  db:\n");
            builder.append("    image: ").append(databaseImage(settings.databaseType)).append("\n");
            builder.append("    env_file:\n");
            builder.append("        - ./db/secrets.txt\n");
            builder.append("    volumes:\n");
            builder.append("       - vol_db:/var/lib/mysql\n");
            builder.append("    ports:\n");
            builder.append("      - \"").append(databasePorts(settings.databaseType)).append("\"\n");
        }

        if (settings.includeReverseProxy)
        {
            builder.append("\n  proxy:\n");
            builder.append("    image: traefik:v3\n");
            builder.append("    ports:\n");
            builder.append("      - \"80:80\"\n");
            builder.append("      - \"443:443\"\n");
            builder.append("    volumes:\n");
            builder.append("       - vol_certs:/shared/certs/\n");
            builder.append("       - ./proxy/config.toml:/etc/traefik/traefik.toml\n");
            builder.append("       - /var/run/docker.sock:/var/run/docker.sock");
        }

        if (settings.includeDatabase ||  settings.includeReverseProxy)
        {
            builder.append("\n\nvolumes:\n");
            if (settings.includeDatabase)
            {
                builder.append("  vol_db:\n");
            }
            if (settings.includeReverseProxy)
            {
                builder.append("  vol_certs:\n");
            }
        }

        return builder.toString();
    }

    private static @NotNull String dbSecretsFile(@NotNull Settings settings)
    {
        StringBuilder builder = new StringBuilder();
        switch (settings.databaseType)
        {
            case "MySQL": case "MariaDB":
                builder.append("MYSQL_ROOT_PASSWORD=").append(QuickRandom.generateString(24));
                builder.append("\nMYSQL_DATABASE=db_").append(settings.appName);
                builder.append("\nMYSQL_USER=").append(settings.appName).append("_user");
                builder.append("\nMYSQL_PASSWORD=").append(QuickRandom.generateString(14));
                builder.append("\nDB_HOST=db");
                break;
            case "Postgres":
                builder.append("POSTGRES_PASSWORD=").append(QuickRandom.generateString(24));
                builder.append("\nPOSTGRES_DB=db_").append(settings.appName);
                builder.append("\nPOSTGRES_USER=").append(settings.appName).append("_user");
                builder.append("\nDB_HOST=db");
                break;
            case "MSSQL":
                builder.append("ACCEPT_EULA=Y");
                builder.append("\nMSSQL_SA_PASSWORD=").append(QuickRandom.generateString(24));
                builder.append("\nDB_HOST=db");
                break;
        }
        return  builder.toString();
    }

    private static @NotNull String cfSecretsFile()
    {
        StringBuilder builder = new StringBuilder();
        builder.append("LUCEE_ADMIN_ENABLES=true\n");
        builder.append("LUCEE_ADMIN_PASSWORD=").append(QuickRandom.generateString(8));
        return  builder.toString();
    }

    private static @NotNull String proxyConfigToml()
    {
        return """
                ################################################################
                #
                # Configuration of Proxy Application for Traefik
                #
                ################################################################
                ################################################################
                # Global configuration
                ################################################################
                [global]
                checkNewVersion = true
                sendAnonymousUsage = true
                ################################################################
                # Entrypoints configuration
                ################################################################
                # Entrypoints definition
                #
                # Optional
                # Default:
                [entryPoints]
                [entryPoints.web]
                address = ":80"
                [entryPoints.web.http]
                [entryPoints.web.http.redirections]
                [entryPoints.web.http.redirections.entryPoint]
                to = "websecure"
                scheme = "https"
                [entryPoints.websecure]
                address = ":443"
                ################################################################
                # Traefik logs configuration
                ################################################################
                # Traefik logs
                # Enabled by default and log to stdout
                #
                # Optional
                #
                [log]
                # Log level
                #
                # Optional
                # Default: "ERROR"
                #
                level = "ERROR"
                # Sets the filepath for the traefik log. If not specified, stdout will be used.
                # Intermediate directories are created if necessary.
                #
                # Optional
                # Default: os.Stdout
                #
                # Format is either "json" or "common".
                #
                # Optional
                # Default: "common"
                #
                format = "common"
                ################################################################
                # Access logs configuration
                ################################################################
                # Enable access logs
                # By default it will write to stdout and produce logs in the textual
                # Common Log Format (CLF), extended with additional fields.
                #
                # Optional
                #
                [accessLog]
                # Sets the file path for the access log. If not specified, stdout will be used.
                # Intermediate directories are created if necessary.
                #
                # Optional
                # Default: os.Stdout
                #
                # Format is either "json" or "common".
                #
                # Optional
                # Default: "common"
                #
                format = "common"
                ################################################################
                # API and dashboard configuration
                ################################################################
                # Enable API and dashboard
                [api]
                # Enable the API in insecure mode
                #
                # Optional
                # Default: false
                #
                insecure = false
                # Enabled Dashboard
                #
                # Optional
                # Default: true
                #
                dashboard = false
                ################################################################
                # Docker configuration backend
                ################################################################
                # Enable Docker configuration backend
                [providers.docker]
                # Docker server endpoint. Can be a tcp or a unix socket endpoint.
                #
                # Required
                # Default: "unix:///var/run/docker.sock"
                #
                # endpoint = "tcp://10.10.10.10:2375"
                # Default host rule.
                #
                # Optional
                # Default: "Host(`{{ normalize .Name }}`)"
                #
                # defaultRule = "Host(`{{ normalize .Name }}.localhost`)"
                defaultRule = "PathPrefix(`/`)"
                # Expose containers by default in traefik
                #
                # Optional
                # Default: true
                #
                exposedByDefault = false
                [certificatesResolvers.myresolver.acme]
                email = "user@host.com"
                storage = "/shared/certs/acme.json"
                caServer = "https://acme-staging-v02.api.letsencrypt.org/directory"
                [certificatesResolvers.myresolver.acme.httpChallenge]
                # used during the challenge
                entryPoint = "web"
                """;
    }

    private static @NotNull String databaseImage(@NotNull String databaseType)
    {
        return switch (databaseType)
        {
            case "MySQL" -> "mysql:8.4";
            case "MariaDB" -> "mariadb:11";
            case "MSSQL" -> "mcr.microsoft.com/mssql/server:2022-latest";
            default -> "postgres:16";
        };
    }

    private static @NotNull String databasePorts(@Nullable String databaseType)
    {
        assert databaseType != null;
        return switch (databaseType)
        {
            case "Postgres" -> "5432:5432";
            case "MSSQL" -> "1433:1433";
            default -> "3306:3306";
        };
    }

    public static final class Settings
    {
        public final @NotNull String appName;
        public final @NotNull String luceeVersion;
        public final boolean dockerEnabled;
        public final boolean includeDebuggerPlugin;
        public final boolean includeDatabase;
        public final @NotNull String databaseType;
        public final boolean includeReverseProxy;
        public final @NotNull String domainName;

        public Settings(@NotNull String appName, @NotNull String luceeVersion, boolean dockerEnabled, boolean includeDatabase, @NotNull String databaseType, boolean includeReverseProxy, @NotNull String domainName)
        {
            this(appName, luceeVersion, dockerEnabled, false, includeDatabase, databaseType, includeReverseProxy, domainName);
        }

        public Settings(@NotNull String appName, @NotNull String luceeVersion, boolean dockerEnabled, boolean includeDebuggerPlugin, boolean includeDatabase, @NotNull String databaseType, boolean includeReverseProxy, @NotNull String domainName)
        {
            this.appName = appName;
            this.luceeVersion = luceeVersion;
            this.dockerEnabled = dockerEnabled;
            this.includeDebuggerPlugin = dockerEnabled && includeDebuggerPlugin;
            this.includeDatabase = includeDatabase;
            this.databaseType = databaseType;
            this.includeReverseProxy = includeReverseProxy;
            this.domainName = domainName;
        }
    }

    private static final class Peer implements ProjectGeneratorPeer<Settings>
    {
        private final JPanel panel = new JPanel(new GridBagLayout());
        private final JTextField appNameField = new JTextField("my-cfml-app", 25);
        private final JComboBox<String> luceeVersion = new JComboBox<>(new String[]{"7.0.x", "7.1.x", "8.0.x"});
        private final JCheckBox dockerEnabled = new JCheckBox("Docker-enabled project", true);
        private final JCheckBox includeDebuggerPlugin = new JCheckBox("Include Debugger Plugin", false);
        private final JCheckBox includeDatabase = new JCheckBox("Include database server", false);
        private final JComboBox<String> databaseType = new JComboBox<>(new String[]{"MySQL", "MariaDB", "Postgres", "MSSQL"});
        private final JCheckBox includeReverseProxy = new JCheckBox("Include reverse proxy", false);
        private final JLabel domainNameLabel = new JLabel("Local domain name:");
        private final JTextField domainNameField = new JTextField("my-cfml-app.local", 25);

        private Peer()
        {
            GridBagConstraints c = new GridBagConstraints();
            c.gridx = 0;
            c.gridy = 0;
            c.anchor = GridBagConstraints.WEST;
            c.insets = new Insets(4, 4, 4, 4);
            panel.add(new JLabel("Application name:"), c);

            c.gridx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            panel.add(appNameField, c);

            c.gridy++;
            c.gridx = 0;
            c.fill = GridBagConstraints.NONE;
            panel.add(new JLabel("Lucee version:"), c);

            c.gridx = 1;
            panel.add(luceeVersion, c);

            c.gridy++;
            c.gridx = 0;
            c.gridwidth = 2;
            panel.add(dockerEnabled, c);

            c.gridy++;
            panel.add(includeDebuggerPlugin, c);

            c.gridy++;
            panel.add(includeDatabase, c);

            c.gridy++;
            c.gridx = 0;
            c.gridwidth = 1;
            panel.add(new JLabel("Database type:"), c);

            c.gridx = 1;
            panel.add(databaseType, c);

            c.gridy++;
            c.gridx = 0;
            c.gridwidth = 2;
            panel.add(includeReverseProxy, c);

            c.gridy++;
            c.gridx = 0;
            c.gridwidth = 1;
            panel.add(domainNameLabel, c);

            c.gridx = 1;
            c.fill = GridBagConstraints.HORIZONTAL;
            panel.add(domainNameField, c);

            Runnable updateState = this::updateDynamicState;
            dockerEnabled.addActionListener(e -> updateState.run());
            includeDebuggerPlugin.addActionListener(e -> updateState.run());
            includeDatabase.addActionListener(e -> updateState.run());
            includeReverseProxy.addActionListener(e -> updateState.run());
            updateDynamicState();
        }

        private void updateDynamicState()
        {
            boolean docker = dockerEnabled.isSelected();
            includeDebuggerPlugin.setEnabled(docker);
            includeDatabase.setEnabled(docker);
            includeReverseProxy.setEnabled(docker);

            boolean db = docker && includeDatabase.isSelected();
            databaseType.setEnabled(db);

            boolean proxy = docker && includeReverseProxy.isSelected();
            domainNameLabel.setEnabled(proxy);
            domainNameField.setEnabled(proxy);
        }

        @Override
        public @NotNull JComponent getComponent(@NotNull TextFieldWithBrowseButton myLocationField, @NotNull Runnable checkValid)
        {
            DocumentListener listener = new DocumentListener()
            {
                @Override
                public void insertUpdate(DocumentEvent e)
                {
                    checkValid.run();
                }

                @Override
                public void removeUpdate(DocumentEvent e)
                {
                    checkValid.run();
                }

                @Override
                public void changedUpdate(DocumentEvent e)
                {
                    checkValid.run();
                }
            };
            appNameField.getDocument().addDocumentListener(listener);
            domainNameField.getDocument().addDocumentListener(listener);
            return panel;
        }

        @Override
        public void buildUI(@NotNull SettingsStep settingsStep)
        {
        }

        @Override
        public @NotNull Settings getSettings()
        {
            return new Settings(
                    FileUtilRt.toSystemIndependentName(appNameField.getText().trim()).replace("/", "-").replace("\\", "-"),
                    String.valueOf(luceeVersion.getSelectedItem()),
                    dockerEnabled.isSelected(),
                    dockerEnabled.isSelected() && includeDebuggerPlugin.isSelected(),
                    dockerEnabled.isSelected() && includeDatabase.isSelected(),
                    String.valueOf(databaseType.getSelectedItem()),
                    dockerEnabled.isSelected() && includeReverseProxy.isSelected(),
                    domainNameField.getText().trim()
            );
        }

        @Override
        public @Nullable ValidationInfo validate()
        {
            if (appNameField.getText().trim().isEmpty())
            {
                return new ValidationInfo("Application name is required", appNameField);
            }
            if (dockerEnabled.isSelected() && includeReverseProxy.isSelected() && domainNameField.getText().trim().isEmpty())
            {
                return new ValidationInfo("Local domain name is required", domainNameField);
            }
            return null;
        }

        @Override
        public boolean isBackgroundJobRunning()
        {
            return false;
        }
    }
}
