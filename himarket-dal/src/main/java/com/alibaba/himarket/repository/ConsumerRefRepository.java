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

package com.alibaba.himarket.repository;

import com.alibaba.himarket.entity.ConsumerRef;
import com.alibaba.himarket.support.enums.GatewayType;
import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ConsumerRefRepository extends BaseRepository<ConsumerRef, Long> {

    /**
     * Find all consumer references by consumer ID
     *
     * @param consumerId the consumer ID
     * @return the list of consumer references
     */
    List<ConsumerRef> findAllByConsumerId(String consumerId);

    /**
     * Find consumer references by consumer ID and gateway type
     *
     * @param consumerId the consumer ID
     * @param gatewayType the gateway type
     * @param sort the sort order
     * @return the list of consumer references
     */
    List<ConsumerRef> findAllByConsumerIdAndGatewayType(
            String consumerId, GatewayType gatewayType, Sort sort);

    /**
     * Update the configuration of consumer references bound to the specified gateway.
     *
     * @param gatewayId the gateway ID stored in the configuration
     * @param gatewayType the persisted gateway type name
     * @param encryptedGatewayConfig the JSON produced by GatewayConfigConverter
     * @return the number of affected rows
     */
    @Modifying(clearAutomatically = true)
    @Query(
            value =
                    """
                    UPDATE consumer_ref
                    SET gateway_config = :encryptedGatewayConfig
                    WHERE gateway_type = :gatewayType
                      AND JSON_UNQUOTE(JSON_EXTRACT(gateway_config, '$.gatewayId')) = :gatewayId
                    """,
            nativeQuery = true)
    int updateGatewayConfig(
            @Param("gatewayId") String gatewayId,
            @Param("gatewayType") String gatewayType,
            @Param("encryptedGatewayConfig") String encryptedGatewayConfig);
}
