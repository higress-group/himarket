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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.alibaba.himarket.core.exception.BusinessException;
import com.alibaba.himarket.core.exception.ErrorCode;
import com.alibaba.himarket.core.security.ContextHolder;
import com.alibaba.himarket.dto.params.consumer.CreateSubscriptionParam;
import com.alibaba.himarket.dto.result.product.ProductRefResult;
import com.alibaba.himarket.dto.result.product.ProductResult;
import com.alibaba.himarket.entity.Consumer;
import com.alibaba.himarket.entity.ConsumerCredential;
import com.alibaba.himarket.entity.ConsumerRef;
import com.alibaba.himarket.repository.ConsumerCredentialRepository;
import com.alibaba.himarket.repository.ConsumerRefRepository;
import com.alibaba.himarket.repository.ConsumerRepository;
import com.alibaba.himarket.repository.SubscriptionRepository;
import com.alibaba.himarket.service.GatewayService;
import com.alibaba.himarket.service.PortalService;
import com.alibaba.himarket.service.ProductService;
import com.alibaba.himarket.support.consumer.ConsumerAuthConfig;
import com.alibaba.himarket.support.enums.GatewayType;
import com.alibaba.himarket.support.enums.SourceType;
import com.alibaba.himarket.support.gateway.APIGConfig;
import com.alibaba.himarket.support.gateway.GatewayConfig;
import com.alibaba.himarket.support.gateway.HigressConfig;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Sort;

class ConsumerRefRotationTest {

    private final ConsumerRepository consumers = mock(ConsumerRepository.class);
    private final ConsumerRefRepository refs = mock(ConsumerRefRepository.class);
    private final GatewayService gateway = mock(GatewayService.class);
    private final ConsumerCredentialRepository credentials =
            mock(ConsumerCredentialRepository.class);
    private final ProductService products = mock(ProductService.class);
    private final GatewayConfig current = config("gw-current", "east", "rotated");
    private final ProductRefResult productRef = new ProductRefResult();
    private final ConsumerServiceImpl service =
            new ConsumerServiceImpl(
                    mock(PortalService.class),
                    consumers,
                    gateway,
                    mock(ContextHolder.class),
                    credentials,
                    mock(SubscriptionRepository.class),
                    products,
                    refs);

    @BeforeEach
    void setUp() {
        Consumer consumer = Consumer.builder().consumerId("c").developerId("d").build();
        when(consumers.findByConsumerId("c")).thenReturn(Optional.of(consumer));
        when(credentials.findByConsumerId("c")).thenReturn(Optional.of(new ConsumerCredential()));
        ProductResult product = new ProductResult();
        product.setAutoApprove(true);
        when(products.getProduct("p")).thenReturn(product);
        productRef.setGatewayId("gw-current");
        productRef.setSourceType(SourceType.GATEWAY);
        when(products.getProductRef("p")).thenReturn(productRef);
        when(gateway.getGatewayConfig("gw-current")).thenReturn(current);
        when(gateway.authorizeConsumer(eq("gw-current"), any(), same(productRef)))
                .thenReturn(ConsumerAuthConfig.builder().build());
    }

    @Test
    void missSkipsToNextVisibleConsumerInSameRegion() {
        ConsumerRef first = ref("cs-hidden", "gw-a", "east");
        ConsumerRef second = ref("cs-visible", "gw-b", "east");
        candidates(first, ref("cs-west", "gw-west", "west"), second);
        when(gateway.isConsumerExists("cs-hidden", current)).thenReturn(false);
        when(gateway.isConsumerExists("cs-visible", current)).thenReturn(true);

        subscribe();

        verify(gateway).isConsumerExists("cs-hidden", current);
        verify(gateway, never()).isConsumerExists(eq("cs-west"), any());
        verify(gateway).authorizeConsumer("gw-current", "cs-visible", productRef);
        verify(gateway, never()).createConsumer(any(), any(), any());
        verify(refs, never()).delete(any(ConsumerRef.class));
        verify(refs, never()).save(any(ConsumerRef.class));
        assertEquals("gw-b", second.getGatewayConfig().getGatewayId());
    }

    @Test
    void createsOnceAndKeepsOldReferencesWhenAllConsumersAreMissing() {
        candidates(ref("cs-a", "gw-a", "east"), ref("cs-b", "gw-b", "east"));
        when(gateway.isConsumerExists("cs-a", current)).thenReturn(false);
        when(gateway.isConsumerExists("cs-b", current)).thenReturn(false);
        when(gateway.createConsumer(any(), any(), same(current))).thenReturn("cs-new");

        subscribe();

        verify(gateway).isConsumerExists("cs-a", current);
        verify(gateway).isConsumerExists("cs-b", current);
        verify(gateway).createConsumer(any(), any(), same(current));
        verify(gateway).authorizeConsumer("gw-current", "cs-new", productRef);
        verify(refs, never()).delete(any(ConsumerRef.class));
        ArgumentCaptor<ConsumerRef> created = ArgumentCaptor.forClass(ConsumerRef.class);
        verify(refs).save(created.capture());
        assertEquals("cs-new", created.getValue().getGwConsumerId());
    }

    @Test
    void lookupErrorStopsBeforeCreatingOrAuthorizing() {
        candidates(ref("cs-a", "gw-current", "east"), ref("cs-b", "gw-b", "east"));
        when(gateway.isConsumerExists("cs-a", current))
                .thenThrow(new BusinessException(ErrorCode.GATEWAY_ERROR, "Access denied"));

        assertThrows(BusinessException.class, this::subscribe);

        verify(gateway, never()).isConsumerExists(eq("cs-b"), any());
        verify(gateway, never()).createConsumer(any(), any(), any());
        verify(gateway, never()).authorizeConsumer(any(), any(), any());
        verify(refs, never()).delete(any(ConsumerRef.class));
        verify(refs, never()).save(any(ConsumerRef.class));
    }

    @Test
    void rotatedCredentialsReuseEarliestVisibleIdWithoutCheckingLaterIds() {
        candidates(ref("cs-a", "gw-current", "east"), ref("cs-b", "gw-current", "east"));
        when(gateway.isConsumerExists("cs-a", current)).thenReturn(true);
        when(gateway.isConsumerExists("cs-b", current)).thenReturn(true);

        subscribe();

        verify(gateway).isConsumerExists("cs-a", current);
        verify(gateway, never()).isConsumerExists(eq("cs-b"), any());
        verify(gateway).authorizeConsumer("gw-current", "cs-a", productRef);
        verify(gateway, never()).createConsumer(any(), any(), any());
        verify(refs, never()).delete(any(ConsumerRef.class));
    }

    @Test
    void noReferencesCreatesOnceWithoutProbingTheGateway() {
        candidates();
        when(gateway.createConsumer(any(), any(), same(current))).thenReturn("cs-new");

        subscribe();

        verify(gateway, never()).isConsumerExists(any(), any());
        verify(gateway).createConsumer(any(), any(), same(current));
        verify(gateway).authorizeConsumer("gw-current", "cs-new", productRef);
        verify(refs).save(any(ConsumerRef.class));
    }

    @Test
    void higressStillRecreatesMissingConsumers() {
        HigressConfig higressConfig = new HigressConfig();
        higressConfig.setAddress("https://gateway.example");
        current.setGatewayType(GatewayType.HIGRESS);
        current.setApigConfig(null);
        current.setHigressConfig(higressConfig);
        ConsumerRef original =
                ConsumerRef.builder()
                        .consumerId("c")
                        .gatewayType(GatewayType.HIGRESS)
                        .gwConsumerId("missing")
                        .gatewayConfig(current)
                        .build();
        when(refs.findAllByConsumerIdAndGatewayType(
                        "c", GatewayType.HIGRESS, Sort.by(Sort.Direction.ASC, "id")))
                .thenReturn(List.of(original));
        when(gateway.isConsumerExists("missing", current)).thenReturn(false);
        when(gateway.createConsumer(any(), any(), same(current))).thenReturn("cs-new");

        subscribe();

        verify(refs).delete(original);
        verify(gateway).authorizeConsumer("gw-current", "cs-new", productRef);
    }

    private void subscribe() {
        CreateSubscriptionParam param = new CreateSubscriptionParam();
        param.setProductId("p");
        service.subscribeProduct("c", param);
    }

    private void candidates(ConsumerRef... entries) {
        when(refs.findAllByConsumerIdAndGatewayType(
                        "c", GatewayType.APIG_AI, Sort.by(Sort.Direction.ASC, "createAt", "id")))
                .thenReturn(List.of(entries));
    }

    private ConsumerRef ref(String id, String gatewayId, String region) {
        return ConsumerRef.builder()
                .consumerId("c")
                .gatewayType(GatewayType.APIG_AI)
                .gwConsumerId(id)
                .gatewayConfig(config(gatewayId, region, "previous"))
                .build();
    }

    private GatewayConfig config(String gatewayId, String region, String revision) {
        APIGConfig apig = new APIGConfig();
        apig.setRegion(region);
        apig.setAccessKey("test-id-" + revision);
        apig.setSecretKey("test-value-" + revision);
        return GatewayConfig.builder()
                .gatewayType(GatewayType.APIG_AI)
                .gatewayId(gatewayId)
                .apigConfig(apig)
                .build();
    }
}
