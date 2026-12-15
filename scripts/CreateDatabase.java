import java.sql.*;

/** One-time local database creation. Credentials are read from the environment. */
class CreateDatabase {
    public static void main(String[] args) throws Exception {
        String password=System.getenv("DB_PASSWORD");
        try(Connection connection=DriverManager.getConnection("jdbc:postgresql://127.0.0.1:55435/postgres","postgres",password)) {
            for(String name:new String[]{"freight_audit_java","freight_audit_test"}) {
                try(PreparedStatement query=connection.prepareStatement("select 1 from pg_database where datname=?")) {
                    query.setString(1,name);
                    try(ResultSet results=query.executeQuery()) {
                        if(!results.next()) try(Statement create=connection.createStatement()) {create.execute("create database "+name);}
                    }
                }
            }
        }
    }
}
