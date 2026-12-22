package com.staydesk.repository;

import com.staydesk.model.ManagerApprovalRecord;
import org.springframework.data.repository.ListCrudRepository;

public interface ManagerApprovalRepository extends ListCrudRepository<ManagerApprovalRecord, Integer> {
}
