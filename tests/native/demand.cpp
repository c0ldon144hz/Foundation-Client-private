#include "client_state.hpp"
#include <iostream>
#include <fstream>
using namespace foundation;
int main(int argc,char** argv) {
    if(argc!=2) return 2;
    std::filesystem::path dir=argv[1];
    ClientController client(dir/"test.properties");
    int stage=0;
    for(int i=0;i<1200;i++) {
        std::ifstream in(dir/"game-output.log");
        for(std::string line; std::getline(in,line);) {
            auto pos=line.find("FIELD ACTIVATE ");
            if(!stage && pos!=std::string::npos) {
                client.activate(std::to_string(std::stoul(line.substr(pos+15))));
                stage=1;
            }
            if(stage==1 && line.find("FIELD REACTIVATE")!=std::string::npos) {
                client.requestMenu(true);
                stage=2;
            }
            if(line.find("FIELD DONE")!=std::string::npos) return 0;
            if(line.find("FIELD FAILURE")!=std::string::npos) return 3;
        }
        auto s=client.snapshot();
        if(!s.error.empty()) { std::cerr<<s.error; return 4; }
        Sleep(100);
    }
    return 5;
}
