package com.mediamarktsaturn.technolinator.report;

import com.mediamarktsaturn.technolinator.os.ChildEnvironment;
import io.quarkus.logging.Log;
import jakarta.enterprise.context.ApplicationScoped;
import org.eclipse.microprofile.config.ConfigProvider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes secrets from texts which are about to be published in a GitHub repository.
 * <p>
 * Logs of build tools are written by code of the analysed repository, so they are untrusted and might print anything
 * the process has access to. Therefore the exact values of all secrets known to the runtime are replaced first,
 * then well-known secret patterns are removed as a second line of defense.
 */
@ApplicationScoped
public class SecretRedactor {

    public static final String MASK = "[REDACTED]";

    /**
     * What replaces the values of secret environment variables when the environment of a process is shown.
     */
    public static final String ENV_MASK = "***";

    private static final int MIN_SECRET_LENGTH = 6;
    private static final int MIN_SECRET_LINE_LENGTH = 12;

    private static final Pattern SENSITIVE_ENV_NAME = Pattern.compile("(?i)TOKEN|SECRET|PASSWORD|PASSWD|PASSPHRASE|APIKEY|API_KEY|PRIVATE_KEY|ACCESS_KEY|CREDENTIAL");

    // The texts are untrusted and not size limited, so each pattern starts at a literal or at a word start to stay linear.
    private static final Pattern AUTHORIZATION = Pattern.compile("(?i)(authorization[\"']?\\s*[:=]\\s*[\"']?)(?:(?:bearer|basic|token)\\s+)?[^\\s\"']+");
    private static final Pattern BEARER = Pattern.compile("(?i)\\b(bearer\\s+)[A-Za-z0-9._~+/=-]{16,}");
    private static final Pattern URL_CREDENTIALS = Pattern.compile("(?i)(?<![a-z0-9+.-])([a-z][a-z0-9+.-]*://)[^/\\s:@]+:[^/\\s]+@");
    private static final Pattern URL_LONG_USER = Pattern.compile("(?i)(?<![a-z0-9+.-])([a-z][a-z0-9+.-]*://)[^/\\s:@]{20,}@");
    private static final Pattern NPM_AUTH = Pattern.compile("(?i)(_auth(?:token)?|_password)(\\s*=\\s*)\\S+");
    // quotes around the key (JSON) and around the value are covered, a quoted value may contain spaces
    private static final Pattern KEY_VALUE = Pattern.compile(
        "(?i)((?:password|passwd|secret|token|api[_-]?key|apikey|access[_-]?key|private[_-]?key|credentials?)[\"']?)(\\s*[=:]\\s*)"
            + "(?!\\[REDACTED])(?:\"[^\"\\r\\n]*\"|'[^'\\r\\n]*'|[^\\s,;&\"']+)");
    private static final Pattern KNOWN_TOKEN = Pattern.compile(
        "gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|glpat-[A-Za-z0-9_-]{20,}|npm_[A-Za-z0-9]{36}"
            + "|xox[abposr]-[A-Za-z0-9-]{10,}|\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b");
    private static final Pattern JWT = Pattern.compile("eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{5,}");
    private static final Pattern PRIVATE_KEY_BEGIN = Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY(?: BLOCK)?-----");
    private static final Pattern PRIVATE_KEY_END = Pattern.compile("-----END [A-Z ]*PRIVATE KEY(?: BLOCK)?-----");

    /**
     * Secret values, longest first, so that a secret containing another one is replaced completely.
     */
    private final List<String> secrets;

    /**
     * Names of environment variables whose values are secrets, whatever their names look like.
     */
    private final Set<String> sensitiveEnvNames;

    public SecretRedactor() {
        this(collectRuntimeSecrets(), collectSensitiveEnvNames());
    }

    public SecretRedactor(Collection<String> secrets) {
        this(secrets, Set.of());
    }

    public SecretRedactor(Collection<String> secrets, Collection<String> sensitiveEnvNames) {
        this.sensitiveEnvNames = Set.copyOf(sensitiveEnvNames);
        var values = new ArrayList<String>();
        for (var secret : secrets) {
            if (secret == null) {
                continue;
            }
            var trimmed = secret.trim();
            if (trimmed.length() >= MIN_SECRET_LENGTH) {
                values.add(trimmed);
            }
            // multi-line secrets like private keys show up line by line in logs
            if (trimmed.contains("\n")) {
                Arrays.stream(trimmed.split("\\R")).map(String::trim)
                    .filter(line -> line.length() >= MIN_SECRET_LINE_LENGTH)
                    .forEach(values::add);
            }
        }
        this.secrets = values.stream().distinct().sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        var result = text;
        for (var secret : secrets) {
            result = result.replace(secret, MASK);
        }
        result = replaceKeepingPrefix(AUTHORIZATION, result, 1, "");
        result = replaceKeepingPrefix(BEARER, result, 1, "");
        result = replaceKeepingPrefix(URL_CREDENTIALS, result, 1, "@");
        result = replaceKeepingPrefix(URL_LONG_USER, result, 1, "@");
        result = replaceKeepingPrefix(NPM_AUTH, result, 1, 2);
        result = replaceKeepingPrefix(KEY_VALUE, result, 1, 2);
        result = KNOWN_TOKEN.matcher(result).replaceAll(Matcher.quoteReplacement(MASK));
        result = JWT.matcher(result).replaceAll(Matcher.quoteReplacement(MASK));
        return result;
    }

    /**
     * Masks the values of an environment, which is shown to enable others to run the same process:
     * the values of variables looking like holding a secret, named sensitive, or containing a known secret are replaced by {@link #ENV_MASK}.
     * Everything else is kept as it is.
     *
     * @return the environment sorted by name
     */
    public SortedMap<String, String> maskEnvironment(Map<String, String> environment) {
        var result = new TreeMap<String, String>();
        environment.forEach((name, value) -> {
            var secret = ChildEnvironment.isSecretName(name) || sensitiveEnvNames.contains(name);
            result.put(name, secret || value == null || !redact(value).equals(value) ? ENV_MASK : value);
        });
        return result;
    }

    /**
     * Redacts line by line, and removes whole private key blocks.
     */
    public List<String> redactLines(List<String> lines) {
        var result = new ArrayList<String>(lines.size());
        var insideKey = false;
        for (var line : lines) {
            if (insideKey) {
                if (PRIVATE_KEY_END.matcher(line).find()) {
                    insideKey = false;
                }
                continue;
            }
            if (PRIVATE_KEY_BEGIN.matcher(line).find()) {
                result.add(MASK + " (private key)");
                insideKey = !PRIVATE_KEY_END.matcher(line).find();
                continue;
            }
            result.add(redact(line));
        }
        return result;
    }

    private static String replaceKeepingPrefix(Pattern pattern, String text, int prefixGroup, String suffix) {
        return pattern.matcher(text).replaceAll(m -> Matcher.quoteReplacement(m.group(prefixGroup) + MASK + suffix));
    }

    private static String replaceKeepingPrefix(Pattern pattern, String text, int prefixGroup, int separatorGroup) {
        return pattern.matcher(text).replaceAll(m ->
            Matcher.quoteReplacement(m.group(prefixGroup) + m.group(separatorGroup) + MASK));
    }

    static List<String> collectRuntimeSecrets() {
        var values = new ArrayList<String>();
        var config = ConfigProvider.getConfig();
        for (var key : List.of("github.token", "dtrack.apikey", "quarkus.github-app.private-key", "quarkus.github-app.webhook-secret")) {
            try {
                config.getOptionalValue(key, String.class).ifPresent(values::add);
            } catch (RuntimeException e) {
                Log.debugf("Config %s not available as secret", key);
            }
        }

        var env = System.getenv();
        env.forEach((name, value) -> {
            if (SENSITIVE_ENV_NAME.matcher(name).find()) {
                values.add(value);
            }
        });
        // env explicitly named as sensitive, or being exposable to repository configuration, may carry secrets as well
        var names = new ArrayList<String>();
        names.addAll(split(env.get("SENSITIVE_ENV_VARS")));
        names.addAll(split(env.get("ALLOWED_ENV_SUBSTITUTIONS")));
        names.forEach(name -> values.add(env.get(name)));
        return values;
    }

    static List<String> collectSensitiveEnvNames() {
        var env = System.getenv();
        var names = new ArrayList<String>();
        names.addAll(split(env.get("SENSITIVE_ENV_VARS")));
        names.addAll(split(env.get("ALLOWED_ENV_SUBSTITUTIONS")));
        return names;
    }

    private static List<String> split(String commaSeparated) {
        if (commaSeparated == null) {
            return List.of();
        }
        return Arrays.stream(commaSeparated.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }
}
