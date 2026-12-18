/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package com.alibaba.himarket.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alibaba.himarket.core.exception.BusinessException;
import com.alibaba.himarket.core.security.ContextHolder;
import com.alibaba.himarket.dto.params.gateway.UpdateGatewayParam;
import com.alibaba.himarket.entity.ConsumerRef;
import com.alibaba.himarket.entity.Gateway;
import com.alibaba.himarket.repository.ConsumerRefRepository;
import com.alibaba.himarket.repository.GatewayRepository;
import com.alibaba.himarket.service.GatewayService;
import com.alibaba.himarket.service.gateway.APIGOperator;
import com.alibaba.himarket.service.gateway.client.APIGClient;
import com.alibaba.himarket.support.common.Encryptor;
import com.alibaba.himarket.support.enums.GatewayType;
import com.alibaba.himarket.support.gateway.APIGConfig;
import com.alibaba.himarket.support.gateway.GatewayConfig;
import com.aliyun.sdk.service.apig20240327.models.GetGatewayResponse;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedConstruction;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest(
        showSql = false,
        properties = {
            "spring.jpa.hibernate.ddl-auto=none",
            "spring.sql.init.mode=always",
            "spring.sql.init.schema-locations=classpath:db/h2/json-functions.sql"
        })
@ContextConfiguration(classes = GatewayConfigSyncTest.RepositoryConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GatewayConfigSyncTest {

    @Configuration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = Gateway.class)
    @EnableJpaRepositories(basePackageClasses = GatewayRepository.class)
    @Import({GatewayServiceImpl.class, APIGOperator.class})
    static class RepositoryConfig {}

    @MockBean private ContextHolder contextHolder;
    @Autowired private GatewayService gatewayService;
    @Autowired private GatewayRepository gatewayRepository;
    @SpyBean private ConsumerRefRepository consumerRefRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static Object previousKey;
    private final String gatewayId = "gw-" + UUID.randomUUID();
    private final APIGConfig original = config();
    private final UpdateGatewayParam param = new UpdateGatewayParam();

    @BeforeAll
    static void initializeEncryption() {
        previousKey = ReflectionTestUtils.getField(Encryptor.class, "rootKey");
        new Encryptor()
                .setEnvironment(
                        new MockEnvironment()
                                .withProperty(
                                        "encryption.root-key",
                                        UUID.randomUUID().toString().replace("-", "")));
    }

    @AfterAll
    static void restoreEncryption() {
        ReflectionTestUtils.setField(Encryptor.class, "rootKey", previousKey);
    }

    @BeforeEach
    void setUp() {
        // Store JSON as text so H2 does not wrap a bound string in another JSON string.
        jdbcTemplate.execute(
                """
                CREATE TABLE IF NOT EXISTS gateway (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    gateway_id VARCHAR(64) UNIQUE, gateway_name VARCHAR(64),
                    gateway_type VARCHAR(32), admin_id VARCHAR(64), description VARCHAR,
                    apig_config VARCHAR, higress_config VARCHAR, adp_ai_gateway_config VARCHAR,
                    apsara_gateway_config VARCHAR, created_at TIMESTAMP, updated_at TIMESTAMP
                )
                """);
        jdbcTemplate.execute(
                """
                CREATE TABLE IF NOT EXISTS consumer_ref (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    consumer_id VARCHAR(64), gw_consumer_id VARCHAR(64),
                    gateway_type VARCHAR(32), gateway_config VARCHAR NOT NULL,
                    created_at TIMESTAMP, updated_at TIMESTAMP
                )
                """);
        param.setGatewayName(gatewayId);
        param.setApigConfig(config());
    }

    @ParameterizedTest
    @EnumSource(
            value = GatewayType.class,
            names = {"APIG_AI", "APIG_API"})
    void updatesOnlyMatchingReferencesAndEncryptsTheSnapshot(GatewayType type) {
        saveGateway(type);
        Long first = saveRef(gatewayId, type);
        Long second = saveRef(gatewayId, type);
        Long otherGateway = saveRef("another-gateway", type);
        Long otherType =
                saveRef(gatewayId, type.isAIGateway() ? GatewayType.APIG_API : GatewayType.APIG_AI);

        updateGateway(gatewayId);

        assertEquals(
                param.getApigConfig(), gatewayService.getGatewayConfig(gatewayId).getApigConfig());
        assertEquals(param.getApigConfig(), savedConfig(first));
        assertEquals(param.getApigConfig(), savedConfig(second));
        assertEquals(original, savedConfig(otherGateway));
        assertEquals(original, savedConfig(otherType));
        String stored =
                jdbcTemplate.queryForObject(
                        "SELECT gateway_config FROM consumer_ref WHERE id = ?",
                        String.class,
                        first);
        assertFalse(stored.contains(param.getApigConfig().getAccessKey()));
        assertFalse(stored.contains(param.getApigConfig().getSecretKey()));
    }

    @Test
    void secretKeyOnlyRotationAndResubmissionRepairStaleReferences() {
        saveGateway(GatewayType.APIG_AI);
        param.getApigConfig().setAccessKey(original.getAccessKey());
        Long first = saveRef(gatewayId, GatewayType.APIG_AI);

        updateGateway(gatewayId);
        assertEquals(param.getApigConfig(), savedConfig(first));

        // A concurrent subscription may have saved the previous configuration after the update.
        Long stale = saveRef(gatewayId, GatewayType.APIG_AI);
        updateGateway(gatewayId);
        assertEquals(param.getApigConfig(), savedConfig(stale));
    }

    @Test
    void deniedOrTimedOutValidationDoesNotUpdateEitherTable() {
        saveGateway(GatewayType.APIG_AI);
        Long id = saveRef(gatewayId, GatewayType.APIG_AI);
        GetGatewayResponse denied = mock(GetGatewayResponse.class);
        when(denied.getStatusCode()).thenReturn(403);

        assertThrows(
                BusinessException.class,
                () -> updateGateway(CompletableFuture.completedFuture(denied)));
        assertThrows(
                BusinessException.class,
                () -> updateGateway(CompletableFuture.failedFuture(new TimeoutException())));

        verify(consumerRefRepository, never())
                .updateGatewayConfig(anyString(), anyString(), anyString());
        assertEquals(original, gatewayService.getGatewayConfig(gatewayId).getApigConfig());
        assertEquals(original, savedConfig(id));
    }

    @Test
    void wrongGatewayInResponseLeavesBothTablesUnchanged() {
        saveGateway(GatewayType.APIG_AI);
        Long id = saveRef(gatewayId, GatewayType.APIG_AI);

        assertThrows(BusinessException.class, () -> updateGateway("wrong-id"));

        assertEquals(original, gatewayService.getGatewayConfig(gatewayId).getApigConfig());
        assertEquals(original, savedConfig(id));
    }

    @Test
    void bulkUpdateFailureRollsBackTheFlushedGateway() {
        saveGateway(GatewayType.APIG_AI);
        doThrow(new IllegalStateException("Simulated update failure"))
                .when(consumerRefRepository)
                .updateGatewayConfig(anyString(), anyString(), anyString());

        assertThrows(IllegalStateException.class, () -> updateGateway(gatewayId));

        assertEquals(original, gatewayService.getGatewayConfig(gatewayId).getApigConfig());
    }

    @Test
    void nameOnlyChangeDoesNotCallApigOrRewriteReferences() {
        saveGateway(GatewayType.APIG_AI);
        param.setGatewayName("renamed");
        param.setApigConfig(null);

        try (MockedConstruction<APIGClient> clients = mockConstruction(APIGClient.class)) {
            gatewayService.updateGateway(gatewayId, param);
            assertEquals(0, clients.constructed().size());
        }

        verify(consumerRefRepository, never())
                .updateGatewayConfig(anyString(), anyString(), anyString());
        assertEquals(
                "renamed",
                gatewayRepository.findByGatewayId(gatewayId).orElseThrow().getGatewayName());
        assertEquals(original, gatewayService.getGatewayConfig(gatewayId).getApigConfig());
    }

    private void updateGateway(String returnedId) {
        GetGatewayResponse response = mock(GetGatewayResponse.class, RETURNS_DEEP_STUBS);
        when(response.getStatusCode()).thenReturn(200);
        when(response.getBody().getData().getGatewayId()).thenReturn(returnedId);
        updateGateway(CompletableFuture.completedFuture(response));
    }

    private void updateGateway(CompletableFuture<GetGatewayResponse> result) {
        try (MockedConstruction<APIGClient> clients =
                mockConstruction(
                        APIGClient.class,
                        (client, context) -> {
                            assertSame(param.getApigConfig(), context.arguments().get(0));
                            doReturn(result).when(client).execute(any());
                        })) {
            try {
                gatewayService.updateGateway(gatewayId, param);
            } finally {
                assertEquals(1, clients.constructed().size());
                verify(clients.constructed().get(0)).execute(any());
                verify(clients.constructed().get(0)).close();
            }
        }
    }

    private void saveGateway(GatewayType type) {
        param.setGatewayType(type);
        gatewayRepository.saveAndFlush(
                Gateway.builder()
                        .gatewayId(gatewayId)
                        .gatewayName(gatewayId)
                        .gatewayType(type)
                        .adminId("admin")
                        .apigConfig(original)
                        .build());
    }

    private Long saveRef(String id, GatewayType type) {
        return consumerRefRepository
                .saveAndFlush(
                        ConsumerRef.builder()
                                .consumerId("consumer")
                                .gwConsumerId("cs-" + UUID.randomUUID())
                                .gatewayType(type)
                                .gatewayConfig(
                                        GatewayConfig.builder()
                                                .gatewayId(id)
                                                .gatewayType(type)
                                                .apigConfig(original)
                                                .build())
                                .build())
                .getId();
    }

    private APIGConfig savedConfig(Long id) {
        return consumerRefRepository.findById(id).orElseThrow().getGatewayConfig().getApigConfig();
    }

    private APIGConfig config() {
        APIGConfig config = new APIGConfig();
        config.setRegion("east");
        config.setAccessKey(UUID.randomUUID().toString());
        config.setSecretKey(UUID.randomUUID().toString());
        return config;
    }
}
