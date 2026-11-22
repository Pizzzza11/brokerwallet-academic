package com.example.brokerfi.medal;

import android.util.Log;

import com.example.brokerfi.core.network.ABIUtils;
import com.example.brokerfi.core.network.HTTPUtil;
import com.example.brokerfi.core.security.SecurityUtil;
import com.example.brokerfi.medal.dto.MedalQueryResult;


public class MedalQueryUtil {

    public interface MedalQueryCallback {
        void onSuccess(ABIUtils.MedalQueryResult result);
        void onError(String error);
    }

    public interface GlobalStatsCallback {
        void onSuccess(ABIUtils.GlobalStatsResult result);
        void onError(String error);
    }

    /**
     * Query user medal data / 查询用户勋章数据
     */
    public static void queryUserMedals(String address, String privateKey, MedalQueryCallback callback) {
        try {
            Log.d("MedalQuery", "查询用户勋章，地址: " + address);

            // encoding query function
            String data = ABIUtils.encodeGetUserMedals(address);

            // Send blockchain query using medal contract address
            String response = sendMedalCall(data, privateKey);

            if (response != null && !response.trim().isEmpty()) {
                Log.d("MedalQuery", "收到响应: " + response);

                // Decode response
                ABIUtils.MedalQueryResult result = ABIUtils.decodeGetUserMedals(response);
                callback.onSuccess(result);
            } else {
                Log.w("MedalQuery", "响应为空");
                callback.onError("No response data");
            }
        } catch (Exception e) {
            Log.e("MedalQuery", "查询用户勋章失败", e);
            callback.onError("Query failed: " + e.getMessage());
        }
    }

    /**
     * Query global medal statistics / 查询全局勋章统计
     */
    public static void queryGlobalStats(String privateKey, GlobalStatsCallback callback) {
        try {
            Log.d("MedalQuery", "查询全局勋章统计");

            // encoding query function
            String data = ABIUtils.encodeGetGlobalStats();

            // Send blockchain query using medal contract address
            String response = sendMedalCall(data, privateKey);

            if (response != null && !response.trim().isEmpty()) {
                Log.d("MedalQuery", "收到全局统计响应: " + response);

                // Decode response
                ABIUtils.GlobalStatsResult result = ABIUtils.decodeGetGlobalStats(response);
                callback.onSuccess(result);
            } else {
                Log.w("MedalQuery", "全局统计响应为空");
                callback.onError("No response data");
            }
        } catch (Exception e) {
            Log.e("MedalQuery", "查询全局统计失败", e);
            callback.onError("Query failed: " + e.getMessage());
        }
    }

    /**
     * Send medal contract inquiry request / 发送勋章合约查询请求
     * Use the correct medal contract address: 0x1a202bfa10ea97a742ad22fcb1a7913821bf1b18 / 使用正确的勋章合约地址：0x1a202bfa10ea97a742ad22fcb1a7913821bf1b18
     */
    private static String sendMedalCall(String data, String privateKey) {
        try {
            java.util.concurrent.atomic.AtomicReference<String> reference = new java.util.concurrent.atomic.AtomicReference<>();
            java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);

            // Execute using thread pool
            java.util.concurrent.ExecutorService service = java.util.concurrent.Executors.newCachedThreadPool();
            service.execute(() -> {
                try {
                    // Use medal contract address, standard JSON-RPC eth_call.
                    String medalContractAddr = "0x1a202bfa10ea97a742ad22fcb1a7913821bf1b18";
                    String from = privateKey == null || privateKey.isEmpty()
                            ? null
                            : "0x" + com.example.brokerfi.core.security.SecurityUtil.GetAddress(privateKey);
                    String response = com.example.brokerfi.core.blockchain.DashEthCall.directEthCallRaw(
                            com.example.brokerfi.core.config.ChainConfig.CHAIN_JSON_RPC_URL,
                            from,
                            medalContractAddr,
                            data);
                    reference.set(response);
                    latch.countDown();
                    return;
                } catch (Exception e) {
                    e.printStackTrace();
                }
                reference.set(null);
                latch.countDown();
            });

            try {
                latch.await();
            } catch (InterruptedException e) {
                e.printStackTrace();
            }
            return reference.get();
        } catch (Exception e) {
            Log.e("MedalQuery", "发送勋章合约查询失败", e);
            return null;
        }
    }
}
