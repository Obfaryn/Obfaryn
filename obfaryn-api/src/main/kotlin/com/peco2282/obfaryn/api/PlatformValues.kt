package com.peco2282.obfaryn.api

/**
 * Represents the default implementation of the `PlatformMetadata` interface.
 *
 * This class provides a standard way to encapsulate metadata details pertaining to a specific platform.
 * It includes properties such as a unique identifier, display name, implementation version, API version,
 * and a descriptive summary, adhering to the contract defined by the `PlatformMetadata` interface.
 *
 * @property id A unique identifier for the platform, typically a string in a canonical format.
 * @property displayName A human-readable name of the platform for display purposes.
 * @property implementationVersion The implementation-specific version of the platform.
 * @property apiVersion The API version supported by the platform, defaulting to the predefined platform constant.
 * @property description A caller-supplied description; the four-argument constructor generates one.
 *
 * @constructor Creates an instance of `DefaultPlatformMetadata` with specified metadata properties.
 * Secondary constructors allow initialization using either a preconfigured `PlatformMetadataBuilder` or
 * by providing specific values for required properties.
 * Direct constructors do not validate the values. Use [PlatformProvider.metadata] when
 * non-blank strings and a positive API version must be enforced during construction.
 *
 * ```kotlin
 * val metadata: PlatformMetadata = DefaultPlatformMetadata(
 *   id = "example",
 *   displayName = "Example framework",
 *   implementationVersion = "1.0.0",
 *   description = "Support for example applications",
 * )
 * ```
 * These are ordinary implementation objects, not data classes; callers needing value comparison
 * should compare the metadata properties rather than relying on structural equality.
 */
class DefaultPlatformMetadata(
  override val id: String,
  override val displayName: String,
  override val implementationVersion: String,
  override val apiVersion: Int = PlatformApi.VERSION,
  override val description: String
) : PlatformMetadata {
  /**
   * Secondary constructor for `DefaultPlatformMetadata`.
   *
   * This constructor initializes a `DefaultPlatformMetadata` instance using the provided platform metadata properties.
   * The description is automatically generated based on the given `id`, `displayName`, `implementationVersion`, and
   * `apiVersion`, in the format: `"$displayName ($id) [${implementationVersion}, API ${apiVersion}]"`
   *
   * @param id A unique identifier for the platform.
   * @param displayName A human-readable name of the platform.
   * @param implementationVersion The version of the platform's implementation.
   * @param apiVersion The version of the supported platform API. Defaults to the constant `PlatformApi.VERSION`.
   */
  constructor(id: String, displayName: String, implementationVersion: String, apiVersion: Int = PlatformApi.VERSION) :
    this(id, displayName, implementationVersion, apiVersion, "$displayName ($id) [${implementationVersion}, API ${apiVersion}]")
  internal constructor(builder: PlatformMetadataBuilder) :
    this(builder.id, builder.displayName, builder.implementationVersion, builder.apiVersion, builder.description)
}

/**
 * Implementation of the `PlatformMetadataBuilder` interface for constructing
 * platform metadata objects.
 *
 * This class facilitates the creation of `PlatformMetadata` instances by
 * providing mutable properties for platform identification, versioning, and
 * descriptive details. It serves as a concrete builder for the platform metadata
 * configuration, adhering to the contract defined by the `PlatformMetadataBuilder`
 * interface.
 * All string properties initially contain an empty string, including [description]. Assign
 * each before [build]; unlike the four-argument [DefaultPlatformMetadata] constructor, this
 * builder does not derive a description from the other properties.
 * ```kotlin
 * val metadata = MetadataBuilderImpl().apply {
 *   id = "example"
 *   displayName = "Example framework"
 *   implementationVersion = "1.0.0"
 *   description = "Example platform support"
 * }.build()
 * ```
 *
 * @see PlatformMetadataBuilder
 * @see PlatformMetadata
 * @see DefaultPlatformMetadata
 */
class MetadataBuilderImpl : PlatformMetadataBuilder {
  /**
   * A unique identifier for the platform metadata being constructed.
   *
   * This property represents a mutable string used to specify the unique
   * identifier associated with a particular platform metadata instance. It is
   * designed to be set during the metadata creation process and used as part of
   * the metadata representation.
   */
  override var id: String = ""

  /**
   * The human-readable name representing the platform metadata.
   *
   * This property allows specifying a descriptive display name for the platform metadata
   * being constructed. It is intended to provide a user-friendly identifier for the platform
   * details being configured.
   */
  override var displayName: String = ""

  /**
   * The implementation version of the platform metadata being constructed.
   *
   * This property represents a mutable string used to specify the version
   * of the implementation associated with the platform metadata. It is intended
   * to provide versioning details for the constructed platform metadata instance.
   */
  override var implementationVersion: String = ""

  /**
   * The API version associated with the platform metadata being constructed.
   *
   * This property specifies the version of the API that the platform metadata
   * conforms to. It is mutable, allowing the version to be configured during
   * the platform metadata construction process. By default, it is initialized
   * to the value defined by `PlatformApi.VERSION`.
   */
  override var apiVersion: Int = PlatformApi.VERSION

  /**
   * A detailed textual explanation or summary associated with the metadata being built.
   * This property can be modified to provide additional context or clarification
   * related to the metadata object being constructed.
   */
  override var description: String = ""

  /**
   * Validates the current fields and creates metadata independent of subsequent builder changes.
   *
   * @return A new [DefaultPlatformMetadata] containing the current property values.
   * @throws IllegalStateException If any string property is blank or [apiVersion] is not positive.
   */
  fun build(): PlatformMetadata = let {
    check(id.isNotBlank()) { "Platform metadata ID must not be blank" }
    check(displayName.isNotBlank()) { "Platform metadata display name must not be blank" }
    check(implementationVersion.isNotBlank()) { "Platform metadata implementation version must not be blank" }
    check(apiVersion > 0) { "Platform metadata API version must be greater than 0" }
    check(description.isNotBlank()) { "Platform metadata description must not be blank" }
    DefaultPlatformMetadata(this)
  }
}

/**
 * Default implementation of the [PlatformDetection] interface.
 *
 * This class is responsible for defining the detection of a platform and determining
 * both the confidence level and the reasons supporting the detection. The confidence
 * is represented as an integer percentage between 0 and 100, while the reasons are
 * provided as a list of descriptive strings.
 *
 * @property confidence Confidence level for the platform detection, expressed as a percentage.
 * The value must be between 0 and 100 inclusive, where higher values indicate greater certainty.
 * An exception is thrown if the specified value does not fall within the valid range.
 *
 * @property reasons A list of strings that justify or explain the assessed confidence level.
 * These reasons provide context to the analysis and the final detection assessment.
 * @param reasons Explanations copied into a list when this instance is constructed.
 * @throws IllegalArgumentException If [confidence] is outside `0..100`.
 */
class DefaultPlatformDetection(
  override val confidence: Int,
  reasons: Iterable<String> = emptyList(),
) : PlatformDetection {
  init {
    require(confidence in 0..100) { "Platform detection confidence must be between 0 and 100" }
  }

  /** Construction-time copy of the supplied explanations; later iterable changes are not reflected. */
  override val reasons: List<String> = reasons.toList()
}

/**
 * A concrete implementation of the `PlatformOptions` interface that utilizes a map
 * to represent a set of platform-specific configurable options.
 *
 * This class allows retrieval of key-value option pairs, where the keys are option names
 * and the values are their corresponding string representations.
 * The supplied map is copied at construction, so later changes to it do not affect these options.
 * Keys are looked up exactly as supplied; values are neither trimmed nor otherwise normalized.
 * ```kotlin
 * val options = MapPlatformOptions(mapOf("enabled" to "TRUE", "limit" to "12"))
 * val enabled = options.boolean("enabled", false) // true
 * val limit = options.integer("limit", 1) // 12
 * val missing = options["unknown"] // null
 * ```
 * Copying does not validate values. Parsing and missing-required-option errors occur when the
 * corresponding [PlatformOptions] helper is called, not when this object is constructed.
 *
 * @constructor Creates a new instance of `MapPlatformOptions` with the specified map
 * of option keys and values. If no map is provided, an empty map is used by default.
 *
 * @param values A map representing the platform options, where the key is the option name
 * and the value is its corresponding string value.
 */
class MapPlatformOptions(values: Map<String, String> = emptyMap()) : PlatformOptions {
  private val values = values.toMap()
  /**
   * Keys supplied at construction, including keys unknown to the consuming platform. Returns a
   * detached snapshot, so a caller (including a Java caller using the raw `Set`) cannot remove a
   * key through this set and so change what [get] later resolves.
   */
  override val names: Set<String> get() = values.keys.toSet()
  /** Returns the exact stored string, or `null` for an absent, case-sensitive key. */
  override fun get(name: String): String? = values[name]
}
