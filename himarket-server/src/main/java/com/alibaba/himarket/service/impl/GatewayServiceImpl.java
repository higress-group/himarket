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

import com.alibaba.himarket.converter.GatewayConfigConverter;
import com.alibaba.himarket.core.constant.Resources;
import com.alibaba.himarket.core.exception.BusinessException;
import com.alibaba.himarket.core.exception.ErrorCode;
import com.alibaba.himarket.core.security.ContextHolder;
import com.alibaba.himarket.core.utils.IdGenerator;
import com.alibaba.himarket.dto.params.gateway.ImportGatewayParam;
import com.alibaba.himarket.dto.params.gateway.QueryAPIGParam;
import com.alibaba.himarket.dto.params.gateway.QueryAdpAIGatewayParam;
import com.alibaba.himarket.dto.params.gateway.QueryApsaraGatewayParam;
import com.alibaba.himarket.dto.params.gateway.QueryGatewayParam;
import com.alibaba.himarket.dto.params.gateway.UpdateGatewayParam;
import com.alibaba.himarket.dto.result.agent.AgentAPIResult;
import com.alibaba.himarket.dto.result.common.PageResult;
import com.alibaba.himarket.dto.result.consumer.CredentialContext;
import com.alibaba.himarket.dto.result.gateway.GatewayResult;
import com.alibaba.himarket.dto.result.httpapi.APIResult;
import com.alibaba.himarket.dto.result.mcp.GatewayMcpServerResult;
import com.alibaba.himarket.dto.result.model.GatewayModelAPIResult;
import com.alibaba.himarket.dto.result.product.ProductRefResult;
import com.alibaba.himarket.entity.Consumer;
import com.alibaba.himarket.entity.ConsumerCredential;
import com.alibaba.himarket.entity.Gateway;
import com.alibaba.himarket.entity.ProductRef;
import com.alibaba.himarket.repository.ConsumerRefRepository;
import com.alibaba.himarket.repository.GatewayRepository;
import com.alibaba.himarket.repository.ProductRefRepository;
import com.alibaba.himarket.service.GatewayService;
import com.alibaba.himarket.service.gateway.APIGOperator;
import com.alibaba.himarket.service.gateway.GatewayOperator;
import com.alibaba.himarket.support.common.Strings;
import com.alibaba.himarket.support.consumer.ConsumerAuthConfig;
import com.alibaba.himarket.support.enums.APIGAPIType;
import com.alibaba.himarket.support.enums.GatewayType;
import com.alibaba.himarket.support.enums.ProductType;
import com.alibaba.himarket.support.gateway.GatewayConfig;
import jakarta.persistence.criteria.Predicate;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeansException;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@SuppressWarnings("unchecked")
@Slf4j
public class GatewayServiceImpl implements GatewayService, ApplicationContextAware {

    private static final GatewayConfigConverter GATEWAY_CONFIG_CONVERTER =
            new GatewayConfigConverter();

    private final GatewayRepository gatewayRepository;
    private final ConsumerRefRepository consumerRefRepository;
    private final ProductRefRepository productRefRepository;
    private final APIGOperator apigOperator;

    private Map<GatewayType, GatewayOperator> gatewayOperators;

    private final ContextHolder contextHolder;

    @Override
    public PageResult<GatewayResult> fetchAPIGGateways(QueryAPIGParam param, int page, int size) {
        return gatewayOperators.get(param.getGatewayType()).fetchGateways(param, page, size);
    }

    @Override
    public PageResult<GatewayResult> fetchAdpGateways(
            QueryAdpAIGatewayParam param, int page, int size) {
        return gatewayOperators.get(GatewayType.ADP_AI_GATEWAY).fetchGateways(param, page, size);
    }

    @Override
    public PageResult<GatewayResult> fetchApsaraGateways(
            QueryApsaraGatewayParam param, int page, int size) {
        return gatewayOperators.get(GatewayType.APSARA_GATEWAY).fetchGateways(param, page, size);
    }

    public void importGateway(ImportGatewayParam param) {
        gatewayRepository
                .findByGatewayId(param.getGatewayId())
                .ifPresent(
                        gateway -> {
                            throw new BusinessException(
                                    ErrorCode.CONFLICT,
                                    String.format(
                                            "%s '%s' already exists",
                                            Resources.GATEWAY, param.getGatewayId()));
                        });

        gatewayRepository
                .findByGatewayName(param.getGatewayName())
                .ifPresent(
                        gateway -> {
                            throw new BusinessException(
                                    ErrorCode.CONFLICT,
                                    String.format(
                                            "%s '%s' already exists",
                                            Resources.GATEWAY, param.getGatewayName()));
                        });

        Gateway gateway = param.convertTo();
        if (gateway.getGatewayType().isHigress()) {
            gateway.setGatewayId(IdGenerator.genHigressGatewayId());
        }
        gateway.setAdminId(contextHolder.getUser());
        gatewayRepository.save(gateway);
    }

    @Override
    @Transactional
    public void updateGateway(String gatewayId, UpdateGatewayParam param) {
        Gateway gateway = findGateway(gatewayId);
        if (!Strings.equals(gateway.getGatewayName(), param.getGatewayName())) {
            gatewayRepository
                    .findByGatewayName(param.getGatewayName())
                    .ifPresent(
                            g -> {
                                throw new BusinessException(
                                        ErrorCode.CONFLICT,
                                        String.format(
                                                "Gateway name '%s' already exists",
                                                param.getGatewayName()));
                            });
        }

        boolean updateApigConfig = param.getGatewayType().isAPIG() && param.getApigConfig() != null;
        if (updateApigConfig) {
            apigOperator.validateGatewayConfig(gateway.getGatewayId(), param.getApigConfig());
        }

        param.update(gateway);
        gatewayRepository.saveAndFlush(gateway);

        if (updateApigConfig) {
            // Native updates bypass the attribute converter on ConsumerRef.gatewayConfig.
            String encryptedGatewayConfig =
                    GATEWAY_CONFIG_CONVERTER.convertToDatabaseColumn(buildGatewayConfig(gateway));
            consumerRefRepository.updateGatewayConfig(
                    gateway.getGatewayId(),
                    gateway.getGatewayType().name(),
                    encryptedGatewayConfig);
        }
    }

    @Override
    public GatewayResult getGateway(String gatewayId) {
        Gateway gateway = findGateway(gatewayId);

        return new GatewayResult().convertFrom(gateway);
    }

    @Override
    public PageResult<GatewayResult> listGateways(QueryGatewayParam param, Pageable pageable) {
        Page<Gateway> gateways = gatewayRepository.findAll(buildGatewaySpec(param), pageable);

        return new PageResult<GatewayResult>()
                .convertFrom(gateways, gateway -> new GatewayResult().convertFrom(gateway));
    }

    @Override
    public void deleteGateway(String gatewayId) {
        Gateway gateway = findGateway(gatewayId);
        // A gateway referenced by a product cannot be deleted.
        if (productRefRepository.existsByGatewayId(gatewayId)) {
            throw new BusinessException(
                    ErrorCode.INVALID_REQUEST, "Gateway is referenced by products");
        }

        gatewayRepository.delete(gateway);
    }

    @Override
    public PageResult<APIResult> fetchAPIs(String gatewayId, String apiType, int page, int size) {
        Gateway gateway = findGateway(gatewayId);
        GatewayType gatewayType = gateway.getGatewayType();

        if (gatewayType.isAPIG()) {
            APIGAPIType type = parseAPIGAPIType(apiType);
            if (type == APIGAPIType.REST) {
                return fetchRESTAPIs(gatewayId, page, size);
            }
            if (type == APIGAPIType.HTTP) {
                return fetchHTTPAPIs(gatewayId, page, size);
            }
        }

        if (gatewayType.isHigress()) {
            return fetchRoutes(gatewayId, page, size);
        }

        throw new BusinessException(
                ErrorCode.INTERNAL_ERROR,
                String.format(
                        "Gateway type %s does not support API type %s", gatewayType, apiType));
    }

    @Override
    public PageResult<APIResult> fetchHTTPAPIs(String gatewayId, int page, int size) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchHTTPAPIs(gateway, page, size);
    }

    @Override
    public PageResult<APIResult> fetchRESTAPIs(String gatewayId, int page, int size) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchRESTAPIs(gateway, page, size);
    }

    @Override
    public PageResult<APIResult> fetchRoutes(String gatewayId, int page, int size) {
        return null;
    }

    @Override
    public PageResult<GatewayMcpServerResult> fetchMcpServers(
            String gatewayId, int page, int size) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchMcpServers(gateway, page, size);
    }

    @Override
    public GatewayMcpServerResult fetchMcpServer(String gatewayId, String mcpServerId) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchMcpServer(gateway, mcpServerId);
    }

    @Override
    public PageResult<AgentAPIResult> fetchAgentAPIs(String gatewayId, int page, int size) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchAgentAPIs(gateway, page, size);
    }

    @Override
    public PageResult<GatewayModelAPIResult> fetchModelAPIs(String gatewayId, int page, int size) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchModelAPIs(gateway, page, size);
    }

    @Override
    public String fetchAPIConfig(String gatewayId, Object config) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchAPIConfig(gateway, config);
    }

    @Override
    public String fetchMcpConfig(String gatewayId, Object conf) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchMcpConfig(gateway, conf);
    }

    @Override
    public CredentialContext fetchApiCredential(
            String gatewayId, ProductType productType, ProductRef productRef) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchApiCredential(gateway, productType, productRef);
    }

    @Override
    public String fetchAgentConfig(String gatewayId, Object conf) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchAgentConfig(gateway, conf);
    }

    @Override
    public String fetchModelConfig(String gatewayId, Object conf) {
        Gateway gateway = findGateway(gatewayId);
        return getOperator(gateway).fetchModelConfig(gateway, conf);
    }

    @Override
    public String createConsumer(
            Consumer consumer, ConsumerCredential credential, GatewayConfig config) {
        return gatewayOperators
                .get(config.getGatewayType())
                .createConsumer(consumer, credential, config);
    }

    @Override
    public void updateConsumer(
            String gwConsumerId, ConsumerCredential credential, GatewayConfig config) {
        gatewayOperators
                .get(config.getGatewayType())
                .updateConsumer(gwConsumerId, credential, config);
    }

    @Override
    public void deleteConsumer(String gwConsumerId, GatewayConfig config) {
        gatewayOperators.get(config.getGatewayType()).deleteConsumer(gwConsumerId, config);
    }

    @Override
    public boolean isConsumerExists(String gwConsumerId, GatewayConfig config) {
        return gatewayOperators.get(config.getGatewayType()).isConsumerExists(gwConsumerId, config);
    }

    @Override
    public ConsumerAuthConfig authorizeConsumer(
            String gatewayId, String gwConsumerId, ProductRefResult productRef) {
        Gateway gateway = findGateway(gatewayId);
        Object refConfig;
        if (gateway.getGatewayType().isHigress()) {
            refConfig = productRef.getHigressRefConfig();
        } else if (gateway.getGatewayType().isAdpAIGateway()) {
            refConfig = productRef.getAdpAIGatewayRefConfig();
        } else if (gateway.getGatewayType().isApsaraGateway()) {
            refConfig = productRef.getApsaraGatewayRefConfig();
        } else {
            refConfig = productRef.getApigRefConfig();
        }
        return getOperator(gateway).authorizeConsumer(gateway, gwConsumerId, refConfig);
    }

    @Override
    public void revokeConsumerAuthorization(
            String gatewayId, String gwConsumerId, ConsumerAuthConfig config) {
        Gateway gateway = findGateway(gatewayId);

        getOperator(gateway).revokeConsumerAuthorization(gateway, gwConsumerId, config);
    }

    @Override
    public GatewayConfig getGatewayConfig(String gatewayId) {
        return buildGatewayConfig(findGateway(gatewayId));
    }

    private GatewayConfig buildGatewayConfig(Gateway gateway) {
        return GatewayConfig.builder()
                .gatewayType(gateway.getGatewayType())
                .apigConfig(gateway.getApigConfig())
                .higressConfig(gateway.getHigressConfig())
                .adpAIGatewayConfig(gateway.getAdpAIGatewayConfig())
                .apsaraGatewayConfig(gateway.getApsaraGatewayConfig())
                .gatewayId(gateway.getGatewayId())
                .build();
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        Map<String, GatewayOperator> operators =
                applicationContext.getBeansOfType(GatewayOperator.class);

        gatewayOperators =
                operators.values().stream()
                        .collect(
                                Collectors.toMap(
                                        operator -> operator.getGatewayType(),
                                        operator -> operator,
                                        (existing, replacement) -> existing));
    }

    private Gateway findGateway(String gatewayId) {
        return gatewayRepository
                .findByGatewayId(gatewayId)
                .orElseThrow(
                        () ->
                                new BusinessException(
                                        ErrorCode.NOT_FOUND, Resources.GATEWAY, gatewayId));
    }

    private GatewayOperator getOperator(Gateway gateway) {
        GatewayOperator gatewayOperator = gatewayOperators.get(gateway.getGatewayType());
        if (gatewayOperator == null) {
            throw new BusinessException(
                    ErrorCode.INTERNAL_ERROR,
                    String.format(
                            "No gateway operator found for gateway type: %s",
                            gateway.getGatewayType()));
        }
        return gatewayOperator;
    }

    @Override
    public List<URI> fetchGatewayUris(String gatewayId) {
        Gateway gateway = findGateway(gatewayId);
        List<URI> gatewayUris = new ArrayList<URI>(getOperator(gateway).fetchGatewayUris(gateway));

        // Shuffle the list
        Collections.shuffle(gatewayUris);
        return gatewayUris;
    }

    private Specification<Gateway> buildGatewaySpec(QueryGatewayParam param) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (param != null && param.getGatewayType() != null) {
                predicates.add(cb.equal(root.get("gatewayType"), param.getGatewayType()));
            }

            String adminId = contextHolder.getUser();
            if (Strings.isNotBlank(adminId)) {
                predicates.add(cb.equal(root.get("adminId"), adminId));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private APIGAPIType parseAPIGAPIType(String apiType) {
        if (Strings.isBlank(apiType)) {
            return null;
        }

        String normalizedApiType = apiType.trim();
        for (APIGAPIType type : APIGAPIType.values()) {
            if (type.name().equalsIgnoreCase(normalizedApiType)
                    || type.getType().equalsIgnoreCase(normalizedApiType)) {
                return type;
            }
        }
        return null;
    }
}
