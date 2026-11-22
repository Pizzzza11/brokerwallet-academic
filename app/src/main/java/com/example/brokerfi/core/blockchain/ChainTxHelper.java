package com.example.brokerfi.core.blockchain;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import com.example.brokerfi.R;
import com.example.brokerfi.core.config.ChainConfig;

import org.json.JSONObject;
import org.web3j.crypto.Credentials;
import org.web3j.crypto.RawTransaction;
import org.web3j.crypto.TransactionEncoder;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.response.EthGetTransactionCount;
import org.web3j.protocol.core.methods.response.EthSendTransaction;
import org.web3j.protocol.http.HttpService;
import org.web3j.utils.Numeric;

import java.math.BigInteger;
import com.example.brokerfi.core.security.SecurityUtil;
import com.example.brokerfi.core.util.MyUtil;


/** Helper for token-related on-chain writes via dash-signed {@code eth_sendTransaction}. */
public final class ChainTxHelper {

    private static final String TAG = "ChainTxHelper";
    /** Roughly 120 seconds of receipt polling to reduce false pending results on slow blocks. */
    private static final int RECEIPT_POLL_MAX = 80;
    private static final long RECEIPT_POLL_DELAY_MS = 1500L;

    public enum ReceiptStatus {
        SUCCESS,
        PENDING,
        FAILED
    }

    private ChainTxHelper() {
    }

    public static String sendContractCall(
            String privateKey,
            String contractAddress,
            String dataHex,
            String valueHex,
            String gasLimitDec,
            String gasPriceDec) {
        if (TextUtils.isEmpty(privateKey) || TextUtils.isEmpty(contractAddress)) {
            return null;
        }

        // Preferred path: sign a standard raw transaction locally and use eth_sendRawTransaction.
        String rawHash = sendRawContractCall(
                privateKey, contractAddress, dataHex, valueHex, gasLimitDec, gasPriceDec);
        if (!TextUtils.isEmpty(rawHash)) {
            return normalizeHash(rawHash);
        }

        if (ChainConfig.useLocalBrokerChainNode()) {
            try {
                String from = SecurityUtil.GetAddress(privateKey);
                String hash = BrokerChainLocalRpc.sendContractTransaction(
                        from,
                        contractAddress,
                        dataHex,
                        valueHex,
                        gasLimitDec,
                        gasPriceDec);
                if (!TextUtils.isEmpty(hash)) {
                    return normalizeHash(hash);
                }
            } catch (Exception e) {
                Log.e(TAG, "local send failed", e);
            }
            return null;
        }

        try {
            String result = DashEthCall.sendSignedTransaction(
                    contractAddress,
                    dataHex,
                    privateKey,
                    valueHex,
                    gasLimitDec,
                    gasPriceDec);
            String hash = parseTransactionHash(result);
            if (!TextUtils.isEmpty(hash)) {
                return hash;
            }
            Log.w(TAG, "gateway send empty hash, raw=" + result);
        } catch (Exception e) {
            Log.e(TAG, "gateway send failed", e);
        }
        return null;
    }

    /**
     * Signs a legacy raw transaction locally and broadcasts it via the standard
     * eth_sendRawTransaction endpoint. Returns null on failure so callers can
     * fall back to the legacy gateway path.
     */
    private static String sendRawContractCall(
            String privateKey,
            String contractAddress,
            String dataHex,
            String valueHex,
            String gasLimitDec,
            String gasPriceDec) {
        Web3j web3j = null;
        try {
            Credentials credentials = Credentials.create(privateKey);
            web3j = Web3j.build(new HttpService(ChainConfig.CHAIN_JSON_RPC_URL));

            String to = ChainAddressUtil.normalizeAddress(contractAddress);
            if (!to.startsWith("0x")) {
                to = "0x" + to;
            }
            String data = TextUtils.isEmpty(dataHex)
                    ? "0x"
                    : (dataHex.startsWith("0x") || dataHex.startsWith("0X") ? dataHex : "0x" + dataHex);

            BigInteger nonce;
            EthGetTransactionCount nonceResponse = web3j.ethGetTransactionCount(
                    credentials.getAddress(), DefaultBlockParameterName.PENDING).send();
            if (nonceResponse.hasError() || nonceResponse.getTransactionCount() == null) {
                return null;
            }
            nonce = nonceResponse.getTransactionCount();

            BigInteger gasLimit = parseDecimal(gasLimitDec, 1500000L);
            BigInteger gasPrice = parseDecimal(gasPriceDec, 1000000000L);
            BigInteger value = parseValue(valueHex);

            RawTransaction rawTransaction = RawTransaction.createTransaction(
                    nonce, gasPrice, gasLimit, to, value, data);
            byte[] signed = TransactionEncoder.signMessage(
                    rawTransaction, ChainConfig.LOCAL_CHAIN_ID, credentials);

            EthSendTransaction response = web3j.ethSendRawTransaction(
                    Numeric.toHexString(signed)).send();
            if (response.hasError()) {
                Log.w(TAG, "eth_sendRawTransaction error: " + response.getError().getMessage());
                return null;
            }
            String hash = response.getTransactionHash();
            return TextUtils.isEmpty(hash) ? null : normalizeHash(hash);
        } catch (Exception e) {
            Log.w(TAG, "raw contract send failed", e);
            return null;
        } finally {
            if (web3j != null) {
                try {
                    web3j.shutdown();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static BigInteger parseDecimal(String value, long fallback) {
        if (TextUtils.isEmpty(value)) {
            return BigInteger.valueOf(fallback);
        }
        try {
            return new BigInteger(value.trim());
        } catch (NumberFormatException e) {
            return BigInteger.valueOf(fallback);
        }
    }

    private static BigInteger parseValue(String valueHex) {
        if (TextUtils.isEmpty(valueHex)) {
            return BigInteger.ZERO;
        }
        String trimmed = valueHex.trim();
        try {
            if (trimmed.startsWith("0x") || trimmed.startsWith("0X")) {
                return new BigInteger(trimmed.substring(2), 16);
            }
            return new BigInteger(trimmed);
        } catch (NumberFormatException e) {
            return BigInteger.ZERO;
        }
    }

    public static boolean waitReceiptSuccess(String txHash, String privateKey) throws InterruptedException {
        return waitReceiptStatus(txHash, privateKey) == ReceiptStatus.SUCCESS;
    }

    /**
     * @return SUCCESS when confirmed, PENDING when the timeout expires before a
     * receipt arrives, and FAILED when the chain reports execution reverted.
     */
    public static ReceiptStatus waitReceiptStatus(String txHash, String privateKey)
            throws InterruptedException {
        if (TextUtils.isEmpty(txHash)) {
            return ReceiptStatus.FAILED;
        }
        String hash = txHash.startsWith("0x") ? txHash : "0x" + txHash;
        for (int i = 0; i < RECEIPT_POLL_MAX; i++) {
            int state = queryReceiptState(hash, privateKey);
            if (state == 1) {
                return ReceiptStatus.SUCCESS;
            }
            if (state == 0) {
                return ReceiptStatus.FAILED;
            }
            Thread.sleep(RECEIPT_POLL_DELAY_MS);
        }
        return ReceiptStatus.PENDING;
    }

    /** Returns -1 for unknown/no receipt yet, 0 for failure, and 1 for success. */
    private static int queryReceiptState(String txHash, String privateKey) {
        if (TextUtils.isEmpty(txHash)) {
            return -1;
        }

        // Raw transactions are confirmed through the standard JSON-RPC receipt.
        int standard = queryStandardReceiptState(txHash);
        if (standard >= 0) {
            return standard;
        }

        // Fallback for transactions sent through the legacy signed gateway.
        try {
            if (!TextUtils.isEmpty(privateKey)) {
                String hashBody = txHash.startsWith("0x") ? txHash.substring(2) : txHash;
                String receiptJson = MyUtil.getTransactionReceipt(hashBody, privateKey);
                if (receiptJson == null) {
                    return -1;
                }
                JSONObject response = new JSONObject(receiptJson.trim());
                JSONObject receipt = response.optJSONObject("result");
                if (receipt == null) {
                    return -1;
                }
                String status = receipt.optString("status", "0x0");
                if ("0x1".equals(status)) {
                    return 1;
                }
                if ("0x0".equals(status)) {
                    return 0;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "receipt check", e);
        }
        return -1;
    }

    private static int queryStandardReceiptState(String txHash) {
        try {
            com.google.gson.JsonObject receipt =
                    BrokerChainLocalRpc.getTransactionReceipt(txHash);
            if (receipt == null) {
                return -1;
            }
            String blockNumber = receipt.has("blockNumber")
                    ? receipt.get("blockNumber").getAsString() : "0x0";
            String blockHash = receipt.has("blockHash")
                    ? receipt.get("blockHash").getAsString() : "";
            // eth_rpc returns a placeholder receipt for unknown hashes; ignore it.
            if ("0x0".equals(blockNumber) || TextUtils.isEmpty(blockHash)
                    || blockHash.matches("0x0+")) {
                return -1;
            }
            String status = receipt.has("status")
                    ? receipt.get("status").getAsString() : "";
            if ("0x1".equals(status)) {
                return 1;
            }
            if ("0x0".equals(status)) {
                return 0;
            }
        } catch (Exception e) {
            Log.w(TAG, "standard receipt check", e);
        }
        return -1;
    }

    public static boolean isReceiptSuccess(String txHash, String privateKey) {
        return queryReceiptState(
                txHash.startsWith("0x") ? txHash : "0x" + txHash,
                privateKey) == 1;
    }

    public static String getSendFailureHint(Context context) {
        if (context == null) {
            return "";
        }
        Context app = context.getApplicationContext();
        if (ChainConfig.useDashChainOnly()) {
            return app.getString(R.string.token_send_failure_hint_dash);
        }
        if (ChainConfig.useLocalBrokerChainNode()) {
            return app.getString(R.string.token_send_failure_hint_local);
        }
        return app.getString(R.string.token_send_failure_hint_network);
    }

    static String parseTransactionHash(String gatewayResponse) {
        if (gatewayResponse == null) {
            return null;
        }
        String trimmed = gatewayResponse.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.startsWith("{")) {
            try {
                JSONObject json = new JSONObject(trimmed);
                if (json.has("error")) {
                    return null;
                }
                String result = json.optString("result", null);
                if (!TextUtils.isEmpty(result) && !"null".equalsIgnoreCase(result)) {
                    return normalizeHash(result);
                }
            } catch (Exception e) {
                Log.w(TAG, "parse gateway json", e);
            }
            return null;
        }
        return normalizeHash(trimmed);
    }

    private static String normalizeHash(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        String v = value.trim();
        if (!v.startsWith("0x") && !v.startsWith("0X")) {
            v = "0x" + v;
        }
        return v.length() >= 66 ? v : null;
    }
}
