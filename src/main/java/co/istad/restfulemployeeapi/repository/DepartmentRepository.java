package co.istad.restfulemployeeapi.repository;

import co.istad.restfulemployeeapi.domain.Department;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DepartmentRepository extends
        JpaRepository<Department, String> {


    List<Department> id(String id);
}
