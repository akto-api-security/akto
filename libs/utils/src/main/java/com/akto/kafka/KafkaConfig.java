package com.akto.kafka;

import java.util.Properties;
import org.apache.kafka.clients.consumer.ConsumerConfig;

import com.akto.dao.context.Context;
import com.akto.util.SecretUtils;

public class KafkaConfig {
  // Kafka authentication configuration constants
  public static final String SECURITY_PROTOCOL = "security.protocol";
  public static final String SASL_MECHANISM = "sasl.mechanism";
  public static final String SASL_JAAS_CONFIG = "sasl.jaas.config";
  public static final String SECURITY_PROTOCOL_SASL_PLAINTEXT = "SASL_PLAINTEXT";
  public static final String SECURITY_PROTOCOL_SASL_SSL = "SASL_SSL";
  public static final String SASL_MECHANISM_PLAIN = "PLAIN";
  public static final String SASL_MECHANISM_SCRAM_SHA_256 = "SCRAM-SHA-256";
  public static final String SASL_MECHANISM_SCRAM_SHA_512 = "SCRAM-SHA-512";

  private final String bootstrapServers;
  private final String groupId;
  private final KafkaConsumerConfig consumerConfig;
  private final KafkaProducerConfig producerConfig;
  private final Serializer keySerializer;
  private final Serializer valueSerializer;

  public static class Builder {
    private String bootstrapServers;
    private String groupId;
    private KafkaConsumerConfig consumerConfig;
    private KafkaProducerConfig producerConfig;
    private Serializer keySerializer;
    private Serializer valueSerializer;

    private Builder() {}

    public Builder setBootstrapServers(String bootstrapServers) {
      this.bootstrapServers = bootstrapServers;
      return this;
    }

    public Builder setGroupId(String groupId) {
      this.groupId = groupId;
      return this;
    }

    public Builder setConsumerConfig(KafkaConsumerConfig consumerConfig) {
      this.consumerConfig = consumerConfig;
      return this;
    }

    public Builder setProducerConfig(KafkaProducerConfig producerConfig) {
      this.producerConfig = producerConfig;
      return this;
    }

    public Builder setKeySerializer(Serializer keySerializer) {
      this.keySerializer = keySerializer;
      return this;
    }

    public Builder setValueSerializer(Serializer valueSerializer) {
      this.valueSerializer = valueSerializer;
      return this;
    }

    public KafkaConfig build() {
      return new KafkaConfig(this);
    }
  }

  private KafkaConfig(Builder builder) {
    this.bootstrapServers = builder.bootstrapServers;
    this.groupId = builder.groupId;
    this.consumerConfig = builder.consumerConfig;
    this.producerConfig = builder.producerConfig;

    this.keySerializer = builder.keySerializer == null ? Serializer.STRING : builder.keySerializer;
    this.valueSerializer =
        builder.valueSerializer == null ? Serializer.STRING : builder.valueSerializer;
  }

  public String getBootstrapServers() {
    return bootstrapServers;
  }

  public String getGroupId() {
    return groupId;
  }

  public KafkaConsumerConfig getConsumerConfig() {
    return consumerConfig;
  }

  public KafkaProducerConfig getProducerConfig() {
    return producerConfig;
  }

  public Serializer getKeySerializer() {
    return keySerializer;
  }

  public Serializer getValueSerializer() {
    return valueSerializer;
  }

  public static Builder newBuilder() {
    return new Builder();
  }

  public Properties toConsumerProperties() {
    Properties properties = new Properties();
    properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
    properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, keySerializer.getDeserializer());
    properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, valueSerializer.getDeserializer());
    properties.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
    properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    if (consumerConfig != null) {
      properties.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, consumerConfig.getMaxPollRecords());
      if (consumerConfig.getFetchMaxBytes() > 0) {
        //TODO: verify 100 * 1024 * 1024 is coming
        properties.put(ConsumerConfig.FETCH_MAX_BYTES_CONFIG, consumerConfig.getFetchMaxBytes());
      }
    }
    addAuthenticationFromEnv(properties);
    return properties;
  }

  /**
   * If AKTO_KAFKA_USERNAME and AKTO_KAFKA_PASSWORD are set, adds SASL/SSL properties to the given Properties.
   * Defaults: SCRAM-SHA-512, SASL_SSL. Same env vars as Helm chart and data-ingestion.
   */
  public static void addAuthenticationFromEnv(Properties properties) {
    String username = SecretUtils.readSecret("AKTO_KAFKA_USERNAME");
    String password = SecretUtils.readSecret("AKTO_KAFKA_PASSWORD");
    if (username == null || username.isEmpty() || password == null || password.isEmpty()) {
      return;
    }
    String saslMechanism = System.getenv().getOrDefault(
        "AKTO_KAFKA_SASL_MECHANISM",
        SASL_MECHANISM_PLAIN);
    String securityProtocol = System.getenv().getOrDefault(
        "AKTO_KAFKA_SECURITY_PROTOCOL",
        SECURITY_PROTOCOL_SASL_PLAINTEXT);
    
    if(Context.accountId.get() == 1758787662){
      saslMechanism = System.getenv().getOrDefault("AKTO_KAFKA_SASL_MECHANISM", SASL_MECHANISM_SCRAM_SHA_512);
      securityProtocol = System.getenv().getOrDefault("AKTO_KAFKA_SECURITY_PROTOCOL",SECURITY_PROTOCOL_SASL_SSL); 
    }
    addAuthenticationProperties(properties, username, password, saslMechanism, securityProtocol);
  }


  /**
   * Adds Kafka SASL authentication properties to the given Properties object.
   * Use addAuthenticationFromEnv(properties) when credentials come from AKTO_KAFKA_* env vars.
   *
   * @param properties       The Properties object to add authentication to
   * @param username         Kafka username
   * @param password         Kafka password
   * @param saslMechanism    SASL mechanism (PLAIN, SCRAM-SHA-256, SCRAM-SHA-512)
   * @param securityProtocol Security protocol (SASL_PLAINTEXT, SASL_SSL)
   */
  public static void addAuthenticationProperties(Properties properties, String username, String password, String saslMechanism, String securityProtocol) {
    properties.put(SECURITY_PROTOCOL, securityProtocol);
    properties.put(SASL_MECHANISM, saslMechanism);

    // Select login module based on mechanism
    String loginModule;
    if (SASL_MECHANISM_PLAIN.equals(saslMechanism)) {
      loginModule = "org.apache.kafka.common.security.plain.PlainLoginModule";
    } else if (SASL_MECHANISM_SCRAM_SHA_256.equals(saslMechanism) ||
               SASL_MECHANISM_SCRAM_SHA_512.equals(saslMechanism)) {
      loginModule = "org.apache.kafka.common.security.scram.ScramLoginModule";
    } else {
      throw new IllegalArgumentException("Unsupported SASL mechanism: " + saslMechanism);
    }

    String jaasConfig = String.format(
        "%s required username=\"%s\" password=\"%s\";",
        loginModule, username, password);
    properties.put(SASL_JAAS_CONFIG, jaasConfig);

    // If using SSL, disable hostname verification for NLB with SSL termination
    if (SECURITY_PROTOCOL_SASL_SSL.equals(securityProtocol)) {
      properties.put("ssl.endpoint.identification.algorithm", "");
    }
  }
}
