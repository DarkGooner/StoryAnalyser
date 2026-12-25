#include <unicode/regex.h>
#include <unicode/unistr.h>
#include <iostream>
#include <fstream>
#include <string>
int main(int argc,char**argv){
  std::ifstream in(argv[1]); std::string line; int bad=0,n=0;
  while(std::getline(in,line)){
    auto tab=line.find('\t'); std::string where=line.substr(0,tab), pat=line.substr(tab+1);
    UErrorCode st=U_ZERO_ERROR; UParseError pe;
    icu::RegexPattern* p=icu::RegexPattern::compile(icu::UnicodeString::fromUTF8(pat),0,pe,st);
    n++;
    if(U_FAILURE(st)){bad++; std::cout<<"FAIL "<<u_errorName(st)<<" @"<<pe.offset<<"  "<<where<<"  "<<pat<<"\n";}
    delete p;
  }
  std::cout<<n<<" patterns, "<<bad<<" failed\n"; return bad?1:0;
}
