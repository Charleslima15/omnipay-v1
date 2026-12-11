package com.omnipay.identity.internal;

import com.omnipay.identity.IssuedKey;
import com.omnipay.identity.Merchants;
import com.omnipay.identity.UnknownMerchantException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Staff operations. Who may call them is decided by the application's security rules. A stand-in for
 * the admin single sign-on with two-person approval that the specification asks for.
 */
@RestController
@RequestMapping("/v1/admin")
class MerchantAdminController {

    record RegisterRequest(String name) {}

    private final Merchants merchants;

    MerchantAdminController(Merchants merchants) {
        this.merchants = merchants;
    }

    @PostMapping("/merchants")
    public ResponseEntity<IssuedKey> register(@RequestBody RegisterRequest request) {
        String name = request.name();
        if (name == null || name.isBlank() || name.length() > 200) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(merchants.register(name));
    }

    @PostMapping("/merchants/{id}/keys")
    public ResponseEntity<IssuedKey> issueKey(@PathVariable("id") UUID merchantId) {
        try {
            return ResponseEntity.status(HttpStatus.CREATED).body(merchants.issueKey(merchantId));
        } catch (UnknownMerchantException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @DeleteMapping("/keys/{keyId}")
    public ResponseEntity<Void> revoke(@PathVariable("keyId") String keyId) {
        return merchants.revokeKey(keyId) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }
}
