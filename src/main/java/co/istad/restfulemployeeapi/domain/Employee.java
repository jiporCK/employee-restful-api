package co.istad.restfulemployeeapi.domain;


import co.istad.restfulemployeeapi.domain.audit.Auditable;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "employees")
@NamedQuery(
        name = "Employee.findActiveHighEarners",
        query = """
                select e from Employee e
                where e.isActive = true
                and e.salary > :salary
                """
)
public class Employee extends Auditable {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(length = 150)
    private String email;

    private String profileUrl;

    @Column(precision = 10, scale = 2)
    private BigDecimal salary;

    @Column(nullable = false)
    private LocalDate hireDate;

    private Boolean isActive;

    private String thumbnail;

    private List<String> images;

    @ManyToOne
    @JoinColumn(
            name = "department_id",
            referencedColumnName = "id"
    )
    private Department department;

}
