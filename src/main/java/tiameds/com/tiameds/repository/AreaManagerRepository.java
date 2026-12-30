package tiameds.com.tiameds.repository;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import tiameds.com.tiameds.entity.User;

import java.util.List;

public interface AreaManagerRepository extends org.springframework.data.repository.Repository<User, Long> {

    /** Users holding the role who were created by the owner, or are a member of one of the owner's labs. */
    @Query("SELECT DISTINCT u FROM User u JOIN u.roles r WHERE r.name = :roleName "
            + "AND (u.createdBy.id = :ownerId "
            + "OR u.id IN (SELECT m.id FROM Lab l JOIN l.members m WHERE l.createdBy.id = :ownerId)) "
            + "ORDER BY u.id")
    List<User> findVisibleToOwner(@Param("roleName") String roleName, @Param("ownerId") Long ownerId);
}
