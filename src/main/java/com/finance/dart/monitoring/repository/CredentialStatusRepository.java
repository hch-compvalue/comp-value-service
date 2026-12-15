package com.finance.dart.monitoring.repository;

import com.finance.dart.monitoring.entity.CredentialStatusEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CredentialStatusRepository extends JpaRepository<CredentialStatusEntity, String> {
}
