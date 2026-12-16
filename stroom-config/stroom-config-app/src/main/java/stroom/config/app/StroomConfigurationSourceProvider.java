/*
 * Copyright 2020 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.config.app;

import stroom.util.io.DiffUtil;
import stroom.util.io.HomeDirProvider;
import stroom.util.io.HomeDirProviderImpl;
import stroom.util.io.PathCreator;
import stroom.util.io.SimplePathCreator;
import stroom.util.io.StreamUtil;
import stroom.util.io.StroomPathConfig;
import stroom.util.io.TempDirProvider;
import stroom.util.io.TempDirProviderImpl;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.yaml.YamlV2Util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.dropwizard.configuration.ConfigurationSourceProvider;
import jakarta.validation.constraints.NotNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

public class StroomConfigurationSourceProvider implements ConfigurationSourceProvider {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StroomConfigurationSourceProvider.class);
    private static final String SOURCE_DEFAULTS = "defaults";
    private static final String SOURCE_YAML = "YAML";
    private static final List<String> JSON_POINTERS_TO_INSPECT = List.of(
            "/server",
            "/logging");
    private static final String APP_CONFIG_JSON_POINTER = "/" + AppConfig.ROOT_PROPERTY_NAME;

    private static final List<String> KEYS_TO_MUTATE = List.of(
            "currentLogFilename",
            "archivedLogFilenamePattern");

    /**
     * Config keys that have been renamed, old name to new.
     *
     * <p>Boot fails when one of these appears, naming both spellings — see
     * {@link #rejectRenamedKeys}. The alternative that was tried first, a {@code @JsonAlias} on
     * {@code AppConfig}, cannot work here: {@link #mergeInDefaultConfig} injects the compiled
     * defaults under the <em>new</em> name, and an alias is another spelling of the same property,
     * so last-one-wins handed the injected default the win and the operator's value was silently
     * discarded on every boot.</p>
     */
    private static final Map<String, String> RENAMED_APP_CONFIG_KEYS = Map.of(
            "visualisationAsset", AppConfig.PROP_NAME_DOCUMENT_ASSET,
            "visualisationAssetDb", AppConfig.PROP_NAME_DOCUMENT_ASSET_DB);

    /**
     * Config keys that have been removed, as JSON pointers under {@code appConfig}, with what to do
     * instead. Boot fails when one is present, saying so, rather than with Jackson's bare
     * unrecognised field.
     */
    private static final Map<String, String> REMOVED_APP_CONFIG_KEYS = Map.of(
            "/index/writer/indexShardWriterCache",
            "remove it; use 'appConfig.index.writer.maxOpenWriters' in place of its maximumSize and "
            + "'appConfig.index.writer.idleClose' in place of its expireAfterAccess",
            "/index/writer/cache",
            "remove it; nothing used it");

    private static final String PATH_CONFIG_JSON_POINTER = APP_CONFIG_JSON_POINTER + "/path";
    private static final String STROOM_HOME_JSON_POINTER = PATH_CONFIG_JSON_POINTER + "/home";
    private static final String STROOM_TEMP_JSON_POINTER = PATH_CONFIG_JSON_POINTER + "/temp";

    private final ConfigurationSourceProvider delegate;
    private final boolean logChanges;

    public StroomConfigurationSourceProvider(final ConfigurationSourceProvider delegate,
                                             final boolean logChanges) {
        this.delegate = delegate;
        this.logChanges = logChanges;
    }

    @Override
    public InputStream open(final String path) throws IOException {
        log("Applying path substitutions to Drop Wizard configuration in file {}",
                Paths.get(path).toAbsolutePath().normalize().toString());

        try (final InputStream in = delegate.open(path)) {
            // This is the yaml tree after passing though the delegate
            // substitutions
            final ObjectMapper mapper = YamlV2Util.getNoIndentMapper();
            final JsonNode rootNode = mapper.readTree(in);

            Objects.requireNonNull(rootNode, () ->
                    LogUtil.message("Config file {} appears to be empty or contains no YAML"));

            // Parse the yaml to find out if the home/temp props have been set so
            // we can construct a PathCreator to do the path substitution on the drop wiz
            // section of the yaml
            final PathCreator pathCreator = getPathCreator(rootNode);
            final Function<String, String> logDirMutator = currLogDir ->
                    pathCreator.toAppPath(currLogDir).toString();

            JSON_POINTERS_TO_INSPECT.forEach(jsonPointerExp ->
                    mutateNodes(rootNode, jsonPointerExp, KEYS_TO_MUTATE, logDirMutator));

            // Before the defaults merge, which is what made the old alias unworkable and would
            // otherwise turn a renamed key into a silent revert to the default.
            rejectRenamedKeys(rootNode, path);

            mergeInDefaultConfig(mapper, rootNode);

            final ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
            mapper.writeValue(byteArrayOutputStream, rootNode);

//            dumpYamlDiff(path, in, mapper, rootNode);

            return new ByteArrayInputStream(byteArrayOutputStream.toByteArray());
        }
    }

    /**
     * Fails the boot when a renamed config key is present, naming the new spelling.
     *
     * <p>Raised here rather than left to Jackson's {@code FAIL_ON_UNKNOWN_PROPERTIES}, which does
     * also fail but reports an unrecognised field without saying what to do about it. A rename is
     * the one config error where the fix can be stated exactly, so it is worth stating.</p>
     *
     * @param rootNode the whole config tree, after substitution
     * @param path     the config file, for the message
     */
    private void rejectRenamedKeys(final JsonNode rootNode, final String path) {
        final JsonNode appConfigNode = rootNode.at(APP_CONFIG_JSON_POINTER);
        if (appConfigNode == null || appConfigNode.isMissingNode()) {
            return;
        }
        final List<String> problems = RENAMED_APP_CONFIG_KEYS.entrySet()
                .stream()
                .filter(entry -> appConfigNode.has(entry.getKey()))
                .map(entry -> LogUtil.message("'{}.{}' is now '{}.{}'",
                        AppConfig.ROOT_PROPERTY_NAME, entry.getKey(),
                        AppConfig.ROOT_PROPERTY_NAME, entry.getValue()))
                .sorted()
                .toList();
        final List<String> removed = REMOVED_APP_CONFIG_KEYS.entrySet()
                .stream()
                .filter(entry -> !appConfigNode.at(entry.getKey()).isMissingNode())
                .map(entry -> LogUtil.message("'{}{}' has been removed: {}",
                        AppConfig.ROOT_PROPERTY_NAME, entry.getKey().replace('/', '.'), entry.getValue()))
                .sorted()
                .toList();

        if (!removed.isEmpty()) {
            throw new RuntimeException(LogUtil.message(
                    "Configuration file {} uses {} config key(s) that have been removed: {}.",
                    Paths.get(path).toAbsolutePath().normalize(),
                    removed.size(),
                    String.join("; ", removed)));
        }
        if (!problems.isEmpty()) {
            throw new RuntimeException(LogUtil.message(
                    "Configuration file {} uses {} config key(s) that have been renamed. "
                    + "Rename them to continue: {}.",
                    Paths.get(path).toAbsolutePath().normalize(),
                    problems.size(),
                    String.join("; ", problems)));
        }
    }

    /**
     * Merge our compile time defaults with the de-serialised config so we have a full tree
     */
    private void mergeInDefaultConfig(final ObjectMapper objectMapper,
                                      final JsonNode rootNode) {
        final JsonNode appConfigNode = rootNode.at(APP_CONFIG_JSON_POINTER);
        final AppConfig defaultConfig = new AppConfig();
        final JsonNode defaultConfigNode = objectMapper.valueToTree(defaultConfig);

        if (appConfigNode == null || appConfigNode.isMissingNode()) {
            ((ObjectNode) rootNode).set(
                    AppConfig.ROOT_PROPERTY_NAME,
                    defaultConfigNode);
            throw new RuntimeException("No config node found at " + APP_CONFIG_JSON_POINTER);
        }

        YamlV2Util.mergeYamlNodeTrees(
                objectMapper,
                objectMapper2 ->
                        appConfigNode,
                objectMapper2 ->
                        objectMapper.valueToTree(defaultConfig));
    }

    private void dumpYamlDiff(final String path,
                              final InputStream in,
                              final ObjectMapper mapper,
                              final JsonNode rootNode) throws IOException {
        in.reset();
        try {
            final String originalYaml = StreamUtil.streamToString(in);
            final String newYaml = mapper.writeValueAsString(rootNode);
            DiffUtil.unifiedDiff(
                    originalYaml,
                    newYaml,
                    true,
                    3,
                    diffLines ->
                            log("Comparing original and modified yaml:\n{}",
                                    String.join("\n", diffLines)));
        } catch (final IOException e) {
            log("Unable to read file " + path, e);
        }
    }


    private void mutateNodes(final JsonNode rootNode,
                             final String jsonPointerExpr,
                             final List<String> names,
                             final Function<String, String> valueMutator) {
        final JsonNode parentNode = rootNode.at(jsonPointerExpr);
        if (parentNode.isMissingNode()) {
            LOGGER.warn("jsonPointerExpr {}, not found in yaml", jsonPointerExpr);
        } else {
            mutateNodes(parentNode, names, valueMutator, jsonPointerExpr);
        }
    }

    private void mutateNodes(final JsonNode parent,
                             final List<String> names,
                             final Function<String, String> valueMutator,
                             final String path) {

        if (parent instanceof ArrayNode) {
            for (int i = 0; i < parent.size(); i++) {
                mutateNodes(parent.get(i), names, valueMutator, path + "/" + i);
            }
        } else if (parent instanceof ObjectNode) {
            parent.fields().forEachRemaining(entry -> {
                final String valueNodePath = path + "/" + entry.getKey();
                if (names.contains(entry.getKey())) {
                    // found our node so mutate it
                    final String value = entry.getValue().textValue();
                    final String newValue = valueMutator.apply(value);
                    log("Replacing value for \"{}\": [{}] => [{}]",
                            valueNodePath, value, newValue);
                    ((ObjectNode) parent).put(entry.getKey(), newValue);
                } else {
                    // not our node so recurse into it
                    mutateNodes(
                            entry.getValue(),
                            names,
                            valueMutator,
                            path + "/" + entry.getKey());
                }
            });
        }
    }

    @NotNull
    private PathCreator getPathCreator(final JsonNode rootNode) {
        Objects.requireNonNull(rootNode);

        final Optional<String> optHome = getNodeValue(rootNode, STROOM_HOME_JSON_POINTER);
        final Optional<String> optTemp = getNodeValue(rootNode, STROOM_TEMP_JSON_POINTER);

        // A vanilla PathConfig with the hard coded defaults
        StroomPathConfig pathConfig = new StroomPathConfig();

        final String homeSource = Objects.equals(pathConfig.getHome(), optHome.orElse(null))
                ? SOURCE_DEFAULTS
                : SOURCE_YAML;
        final String tempSource = Objects.equals(pathConfig.getTemp(), optTemp.orElse(null))
                ? SOURCE_DEFAULTS
                : SOURCE_YAML;

        // Set the values from the YAML if we have them
        pathConfig = optHome.map(pathConfig::withHome)
                .orElse(pathConfig);
        pathConfig = optTemp.map(pathConfig::withTemp)
                .orElse(pathConfig);

        final HomeDirProvider homeDirProvider = new HomeDirProviderImpl(pathConfig);
        final TempDirProvider tempDirProvider = new TempDirProviderImpl(pathConfig, homeDirProvider);
        final PathCreator pathCreator = new SimplePathCreator(homeDirProvider, tempDirProvider);

        log("Using stroom home [{}] from {} for Drop Wizard config path substitutions",
                homeDirProvider.get().toAbsolutePath(),
                homeSource);
        log("Using stroom temp [{}] from {} for Drop Wizard config path substitutions",
                tempDirProvider.get().toAbsolutePath(),
                tempSource);
        return pathCreator;
    }

    private Optional<String> getNodeValue(final JsonNode rootNode, final String jsonPointerExpr) {
        Objects.requireNonNull(rootNode);
        Objects.requireNonNull(jsonPointerExpr);

        final JsonNode node = rootNode.at(jsonPointerExpr);
        if (node.isMissingNode()) {
            return Optional.empty();
        } else {
            return Optional.ofNullable(node.textValue());
        }
    }

    private void log(final String msg, final Object... args) {
        // Use system.out as we have no logger at this point
        if (logChanges) {
            // Use system.out as we have no logger at this point
            System.out.println(LogUtil.message(msg, args));
        }
    }
}
